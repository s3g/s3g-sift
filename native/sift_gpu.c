#include <jni.h>
#include <android/log.h>
#include <android/native_window_jni.h>
#include <stdatomic.h>
#include <stdlib.h>
#include <unistd.h>
#include <webgpu/webgpu.h>
#include "shader.h"

#define ENTRY(name) Java_com_s3g_sift_GpuSpectrum_##name
#define LOG(...) __android_log_print(ANDROID_LOG_INFO, "SiftGPU", __VA_ARGS__)
typedef struct {
    WGPUTexture tex;
    WGPUTextureView view;
    int width, height, channels;
} Plane;
typedef struct {
    ANativeWindow *window;
    WGPUInstance instance;
    WGPUSurface surface;
    WGPUAdapter adapter;
    WGPUDevice device;
    WGPUQueue queue;
    WGPUSurfaceConfiguration config;
    WGPURenderPipeline pipeline;
    WGPUBuffer uniform;
    WGPUBindGroupLayout layout;
    WGPUBindGroup bindings;
    Plane planes[3];
    atomic_bool invalid;
} Renderer;
typedef struct { void *handle; atomic_bool done; } Request;
static void got_adapter(WGPURequestAdapterStatus status, WGPUAdapter value, WGPUStringView msg, void *p, void *q) {
    Request *r = p;
    if (status == WGPURequestAdapterStatus_Success) r->handle = value;
    else LOG("Adapter: %.*s", (int)msg.length, msg.data);
    atomic_store(&r->done, true);
}
static void got_device(WGPURequestDeviceStatus status, WGPUDevice value, WGPUStringView msg, void *p, void *q) {
    Request *r = p;
    if (status == WGPURequestDeviceStatus_Success) r->handle = value;
    else LOG("Device: %.*s", (int)msg.length, msg.data);
    atomic_store(&r->done, true);
}
static void gpu_error(WGPUDevice const *device, WGPUErrorType type, WGPUStringView msg, void *p, void *q) {
    LOG("GPU error: %.*s", (int)msg.length, msg.data);
    atomic_store(&((Renderer *)p)->invalid, true);
}
static void wait_request(Renderer *r, Request *request) {
    while (!atomic_load(&request->done)) {
        wgpuInstanceProcessEvents(r->instance);
        usleep(1000);
    }
}
static void free_plane(Plane *p) {
    if (p->view) wgpuTextureViewRelease(p->view);
    if (p->tex) wgpuTextureRelease(p->tex);
}
static void release(Renderer *r) {
    if (!r) return;
    if (r->bindings) wgpuBindGroupRelease(r->bindings);
    for (int i = 0; i < 3; i++) free_plane(&r->planes[i]);
    if (r->layout) wgpuBindGroupLayoutRelease(r->layout);
    if (r->uniform) wgpuBufferRelease(r->uniform);
    if (r->pipeline) wgpuRenderPipelineRelease(r->pipeline);
    if (r->config.width) wgpuSurfaceUnconfigure(r->surface);
    if (r->queue) wgpuQueueRelease(r->queue);
    if (r->device) wgpuDeviceRelease(r->device);
    if (r->adapter) wgpuAdapterRelease(r->adapter);
    if (r->surface) wgpuSurfaceRelease(r->surface);
    if (r->instance) wgpuInstanceRelease(r->instance);
    if (r->window) ANativeWindow_release(r->window);
    free(r);
}
JNIEXPORT jlong JNICALL ENTRY(create)(JNIEnv *env, jclass cls, jobject surface) {
    Renderer *r = calloc(1,sizeof *r);
    if (!r) return 0;
    r->window = ANativeWindow_fromSurface(env,surface);
    if (!r->window) goto fail;
    WGPUInstanceDescriptor id = WGPU_INSTANCE_DESCRIPTOR_INIT;
    r->instance = wgpuCreateInstance(&id);
    if (!r->instance) goto fail;
    WGPUSurfaceSourceAndroidNativeWindow window = WGPU_SURFACE_SOURCE_ANDROID_NATIVE_WINDOW_INIT;
    window.window = r->window;
    WGPUSurfaceDescriptor sd = WGPU_SURFACE_DESCRIPTOR_INIT;
    sd.nextInChain = &window.chain;
    r->surface = wgpuInstanceCreateSurface(r->instance,&sd);
    if (!r->surface) goto fail;
    WGPURequestAdapterOptions opts = WGPU_REQUEST_ADAPTER_OPTIONS_INIT;
    opts.backendType = WGPUBackendType_Vulkan;
    opts.compatibleSurface = r->surface;
    Request adapter = {0}, device = {0};
    WGPURequestAdapterCallbackInfo ac = WGPU_REQUEST_ADAPTER_CALLBACK_INFO_INIT;
    ac.mode = WGPUCallbackMode_AllowSpontaneous;
    ac.callback = got_adapter;
    ac.userdata1 = &adapter;
    wgpuInstanceRequestAdapter(r->instance,&opts,ac);
    wait_request(r,&adapter);
    r->adapter = adapter.handle;
    if (!r->adapter) goto fail;
    WGPUDeviceDescriptor dd = WGPU_DEVICE_DESCRIPTOR_INIT;
    dd.uncapturedErrorCallbackInfo.callback = gpu_error;
    dd.uncapturedErrorCallbackInfo.userdata1 = r;
    WGPURequestDeviceCallbackInfo dc = WGPU_REQUEST_DEVICE_CALLBACK_INFO_INIT;
    dc.mode = WGPUCallbackMode_AllowSpontaneous;
    dc.callback = got_device;
    dc.userdata1 = &device;
    wgpuAdapterRequestDevice(r->adapter,&dd,dc);
    wait_request(r,&device);
    r->device = device.handle;
    if (!r->device) goto fail;
    r->queue = wgpuDeviceGetQueue(r->device);
    WGPUSurfaceCapabilities caps = WGPU_SURFACE_CAPABILITIES_INIT;
    if (wgpuSurfaceGetCapabilities(r->surface,r->adapter,&caps) != WGPUStatus_Success || !caps.formatCount)
        goto fail;
    r->config = WGPU_SURFACE_CONFIGURATION_INIT;
    r->config.device = r->device;
    r->config.format = caps.formats[0];
    r->config.alphaMode = caps.alphaModes[0];
    wgpuSurfaceCapabilitiesFreeMembers(caps);
    WGPUShaderSourceWGSL code = WGPU_SHADER_SOURCE_WGSL_INIT;
    code.code = (WGPUStringView){shader_source,WGPU_STRLEN};
    WGPUShaderModuleDescriptor sm = WGPU_SHADER_MODULE_DESCRIPTOR_INIT;
    sm.nextInChain = &code.chain;
    WGPUShaderModule shader = wgpuDeviceCreateShaderModule(r->device,&sm);
    WGPUColorTargetState color = WGPU_COLOR_TARGET_STATE_INIT;
    color.format = r->config.format;
    WGPUFragmentState fragment = WGPU_FRAGMENT_STATE_INIT;
    fragment.module = shader;
    fragment.targets = &color;
    fragment.targetCount = 1;
    WGPURenderPipelineDescriptor pd = WGPU_RENDER_PIPELINE_DESCRIPTOR_INIT;
    pd.vertex.module = shader;
    pd.fragment = &fragment;
    r->pipeline = wgpuDeviceCreateRenderPipeline(r->device,&pd);
    wgpuShaderModuleRelease(shader);
    if (atomic_load(&r->invalid) || !r->pipeline) goto fail;
    r->layout = wgpuRenderPipelineGetBindGroupLayout(r->pipeline,0);
    WGPUBufferDescriptor bd = WGPU_BUFFER_DESCRIPTOR_INIT;
    bd.usage = WGPUBufferUsage_Uniform | WGPUBufferUsage_CopyDst;
    bd.size = 48;
    r->uniform = wgpuDeviceCreateBuffer(r->device,&bd);
    LOG("wgpu Vulkan spectrum initialized");
    return (jlong)(intptr_t)r;
fail:
    release(r);
    return 0;
}
JNIEXPORT void JNICALL ENTRY(destroy)(JNIEnv *env, jclass cls, jlong handle) {
    release((Renderer *)(intptr_t)handle);
}
// All entry points are serialized on the TextureView renderer thread.
JNIEXPORT jboolean JNICALL ENTRY(upload)(JNIEnv *env,jclass cls,jlong handle,jint slot,jbyteArray bytes,jint w,jint h) {
    Renderer *r = (Renderer *)(intptr_t)handle;
    if (slot < 0 || slot > 2 || w < 1 || h < 1 || atomic_load(&r->invalid)) return JNI_FALSE;
    int channels = slot == 1 || (slot == 0 && (*env)->GetArrayLength(env,bytes) == (int64_t)w*h*2) ? 2 : 1;
    int stride = w * channels;
    jsize length = (*env)->GetArrayLength(env,bytes);
    if ((int64_t)stride*h != length) return JNI_FALSE;
    Plane *p = &r->planes[slot];
    WGPUExtent3D size = {(uint32_t)w,(uint32_t)h,1};
    if (!p->tex || p->width != w || p->height != h || p->channels != channels) {
        if (r->bindings) { wgpuBindGroupRelease(r->bindings); r->bindings = NULL; }
        free_plane(p);
        WGPUTextureDescriptor td = WGPU_TEXTURE_DESCRIPTOR_INIT;
        td.size = size;
        td.format = channels == 2 ? WGPUTextureFormat_RG8Unorm : WGPUTextureFormat_R8Unorm;
        td.usage = WGPUTextureUsage_CopyDst | WGPUTextureUsage_TextureBinding;
        p->tex = wgpuDeviceCreateTexture(r->device,&td);
        p->view = wgpuTextureCreateView(p->tex,NULL);
        p->width = w;
        p->height = h;
        p->channels = channels;
    }
    WGPUTexelCopyTextureInfo dest = WGPU_TEXEL_COPY_TEXTURE_INFO_INIT;
    dest.texture = p->tex;
    WGPUTexelCopyBufferLayout layout = WGPU_TEXEL_COPY_BUFFER_LAYOUT_INIT;
    layout.bytesPerRow = stride;
    jbyte *data = (*env)->GetByteArrayElements(env,bytes,NULL);
    if (!data) return JNI_FALSE;
    wgpuQueueWriteTexture(r->queue,&dest,data,length,&layout,&size);
    (*env)->ReleaseByteArrayElements(env,bytes,data,JNI_ABORT);
    return !atomic_load(&r->invalid);
}
JNIEXPORT jint JNICALL ENTRY(draw)(JNIEnv *env,jclass cls,jlong handle,jint w,jint h,jfloatArray params) {
    Renderer *r = (Renderer *)(intptr_t)handle;
    if (atomic_load(&r->invalid)) return -1;
    if (w != r->config.width || h != r->config.height) {
        r->config.width = w;
        r->config.height = h;
        wgpuSurfaceConfigure(r->surface,&r->config);
    }
    if (!r->bindings) {
        WGPUBindGroupEntry entries[4];
        for (int i = 0; i < 4; i++) {
            entries[i] = WGPU_BIND_GROUP_ENTRY_INIT;
            entries[i].binding = i;
            if (i < 3) entries[i].textureView = r->planes[i].view;
        }
        entries[3].buffer = r->uniform;
        entries[3].size = 48;
        WGPUBindGroupDescriptor bg = WGPU_BIND_GROUP_DESCRIPTOR_INIT;
        bg.layout = r->layout;
        bg.entries = entries;
        bg.entryCount = 4;
        r->bindings = wgpuDeviceCreateBindGroup(r->device,&bg);
    }
    float u[12];
    (*env)->GetFloatArrayRegion(env,params,0,12,u);
    u[9] = r->config.format == WGPUTextureFormat_BGRA8UnormSrgb || r->config.format == WGPUTextureFormat_RGBA8UnormSrgb;
    wgpuQueueWriteBuffer(r->queue,r->uniform,0,u,sizeof u);
    WGPUSurfaceTexture frame = WGPU_SURFACE_TEXTURE_INIT;
    wgpuSurfaceGetCurrentTexture(r->surface,&frame);
    if (frame.status != WGPUSurfaceGetCurrentTextureStatus_SuccessOptimal &&
        frame.status != WGPUSurfaceGetCurrentTextureStatus_SuccessSuboptimal) {
        if (frame.texture) wgpuTextureRelease(frame.texture);
        if (frame.status == WGPUSurfaceGetCurrentTextureStatus_Outdated) {
            wgpuSurfaceConfigure(r->surface,&r->config);
            return 0;
        }
        return frame.status == WGPUSurfaceGetCurrentTextureStatus_Timeout ? 0 : -1;
    }
    WGPUTextureView target = wgpuTextureCreateView(frame.texture,NULL);
    WGPURenderPassColorAttachment ca = WGPU_RENDER_PASS_COLOR_ATTACHMENT_INIT;
    ca.view = target;
    ca.loadOp = WGPULoadOp_Clear;
    ca.storeOp = WGPUStoreOp_Store;
    WGPURenderPassDescriptor pass = WGPU_RENDER_PASS_DESCRIPTOR_INIT;
    pass.colorAttachmentCount = 1;
    pass.colorAttachments = &ca;
    WGPUCommandEncoder encoder = wgpuDeviceCreateCommandEncoder(r->device,NULL);
    WGPURenderPassEncoder render = wgpuCommandEncoderBeginRenderPass(encoder,&pass);
    wgpuRenderPassEncoderSetPipeline(render,r->pipeline);
    wgpuRenderPassEncoderSetBindGroup(render,0,r->bindings,0,NULL);
    wgpuRenderPassEncoderDraw(render,3,1,0,0);
    wgpuRenderPassEncoderEnd(render);
    wgpuRenderPassEncoderRelease(render);
    WGPUCommandBuffer commands = wgpuCommandEncoderFinish(encoder,NULL);
    wgpuQueueSubmit(r->queue,1,&commands);
    WGPUStatus status = wgpuSurfacePresent(r->surface);
    wgpuCommandBufferRelease(commands);
    wgpuCommandEncoderRelease(encoder);
    wgpuTextureViewRelease(target);
    wgpuTextureRelease(frame.texture);
    return status == WGPUStatus_Success && !atomic_load(&r->invalid) ? 1 : -1;
}
