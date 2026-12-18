package com.s3g.sift;

import android.content.Context;
import android.net.*;
import android.content.res.AssetFileDescriptor;
import android.net.Uri;
import java.net.*;
import java.io.*;
import java.util.*;

final class WifiLibrary implements WifiShare.Library {
    private final SiftFolder folder;
    WifiLibrary(SiftFolder folder) { this.folder = folder; }

    static InetAddress address(Context context) throws IOException {
        ConnectivityManager manager = context.getSystemService(ConnectivityManager.class);
        if (manager != null) for (Network network : manager.getAllNetworks()) {
            NetworkCapabilities caps = manager.getNetworkCapabilities(network);
            LinkProperties links = manager.getLinkProperties(network);
            if (caps == null || !caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || links == null) continue;
            for (LinkAddress link : links.getLinkAddresses()) {
                InetAddress ip = link.getAddress();
                if (ip instanceof Inet4Address && !ip.isLoopbackAddress() && !ip.isLinkLocalAddress())
                    return ip;
            }
        }
        throw new IOException("Connect the THOR to Wi-Fi first");
    }
    public List<WifiShare.Entry> list() throws IOException {
        List<WifiShare.Entry> out = new ArrayList<>();
        for (SiftFolder.Entry file : folder.files(false))
            out.add(new WifiShare.Entry(file.path,file.size,() -> {
                AssetFileDescriptor fd = folder.resolver.openAssetFileDescriptor(file.uri,"r");
                if (fd == null) throw new IOException("File unavailable");
                try { return new WifiShare.Download(fd.createInputStream(),fd.getLength()); }
                catch (IOException | RuntimeException ex) { fd.close(); throw ex; }
            }));
        return out;
    }
    public String receive(String name,long length,InputStream in) throws IOException {
        Uri inbox = folder.directory(folder.root,"Imports");
        Uri staged = folder.stage(inbox,out -> WifiShare.copyExact(in,out,length));
        try {
            Set<String> names = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
            for (SiftFolder.Entry f : folder.children(inbox,"")) names.add(f.path);
            int dot = name.lastIndexOf('.');
            String stem = dot > 0 ? name.substring(0,dot) : name, ext = dot > 0 ? name.substring(dot) : "";
            String dest = name;
            for (int n=2; names.contains(dest); n++) dest = stem + " (" + n + ")" + ext;
            folder.publish(staged,dest);
            return "Imports/" + dest;
        } catch (IOException | RuntimeException ex) {
            folder.discard(staged);
            throw ex;
        }
    }
}
