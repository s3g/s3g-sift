package com.s3g.sift;

import android.net.LocalServerSocket;
import android.net.LocalSocket;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;

/** adbd connects through a local abstract socket. No device TCP listener or Internet permission. */
final class UsbShare implements Closeable {
    static final String SOCKET = "com.s3g.sift.finder.v1";
    private final LocalServerSocket server;
    private final DavVolume volume;
    private final Set<LocalSocket> clients = new HashSet<>();
    private final ExecutorService pool = Executors.newFixedThreadPool(6);
    private volatile boolean closed;

    UsbShare(SiftFolder folder) throws IOException {
        volume = new DavVolume(folder);
        server = new LocalServerSocket(SOCKET);
        new Thread(this::accept, "SIFT USB listener").start();
    }
    private void accept() {
        try {
            while (!closed) {
                LocalSocket client = server.accept();
                synchronized (clients) {
                    try {
                        int uid = client.getPeerCredentials().getUid();
                        if (closed || clients.size() >= 6 || (uid != 2000 && uid != 0)) {
                            client.close();
                            continue;
                        }
                        client.setSoTimeout(45000);
                        clients.add(client);
                        pool.execute(() -> serve(client));
                    } catch (IOException | RuntimeException e) {
                        clients.remove(client);
                        closeSocket(client);
                    }
                }
            }
        } catch (IOException ex) {
            if (!closed) android.util.Log.w("SIFT", "USB listener stopped", ex);
        }
    }
    private void serve(LocalSocket client) {
        try (LocalSocket socket = client) {
            OutputStream out = new BufferedOutputStream(socket.getOutputStream());
            InputStream in = new BufferedInputStream(socket.getInputStream());
            DavHttp request = null;
            try {
                request = new DavHttp(in, out);
                volume.handle(request);
            } catch (IOException | RuntimeException e) {
                if (closed || e instanceof EOFException) return;
                int code = e instanceof DavHttp.Error ? ((DavHttp.Error)e).status : 500;
                if (code == 500) android.util.Log.w("SIFT", "USB transfer failed", e);
                if (request != null && !request.responded) request.empty(code);
                else if (request == null)
                    DavHttp.bytes(out, "HTTP/1.1 " + code + " " + DavHttp.reason(code)
                        + "\r\nConnection: close\r\nContent-Length: 0\r\n\r\n");
            }
            out.flush();
        } catch (IOException ignored) {
            // Finder may cancel an in-flight preview or disconnect.
        } finally {
            synchronized (clients) { clients.remove(client); }
        }
    }
    private static void closeSocket(LocalSocket socket) {
        try { socket.shutdownInput(); } catch (IOException ignored) {}
        try { socket.shutdownOutput(); } catch (IOException ignored) {}
        try { socket.close(); } catch (IOException ignored) {}
    }
    public void close() {
        closed = true;
        synchronized (clients) {
            for (LocalSocket socket : clients) closeSocket(socket);
            pool.shutdownNow();
        }
        try { android.system.Os.shutdown(server.getFileDescriptor(), android.system.OsConstants.SHUT_RDWR); }
        catch (android.system.ErrnoException ignored) {}
        try { server.close(); } catch (IOException ignored) {}
    }
}
