package com.eboard.defect.display;

import android.content.Context;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.net.wifi.WifiManager;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import com.eboard.defect.common.Protocol;

import java.net.InetAddress;
import java.util.ArrayDeque;
import java.util.Deque;

/** Finds RealWear devices running this app on the same Wi-Fi / hotspot. */
final class NsdBrowser {
    private static final String TAG = "NsdBrowser";

    interface Callback {
        /** name = RealWear name, address = "ip:port". Main thread. */
        void onFound(String name, String address);
    }

    private final NsdManager nsd;
    private final WifiManager.MulticastLock lock;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Deque<NsdServiceInfo> toResolve = new ArrayDeque<>();
    private boolean resolving = false;
    private NsdManager.DiscoveryListener listener;
    private Callback callback;

    NsdBrowser(Context ctx) {
        nsd = (NsdManager) ctx.getSystemService(Context.NSD_SERVICE);
        WifiManager wm = (WifiManager) ctx.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
        lock = wm.createMulticastLock("ebox-nsd");
        lock.setReferenceCounted(false);
    }

    void start(Callback cb) {
        stop();
        callback = cb;
        try {
            lock.acquire();
        } catch (Exception ignored) {
            // discovery may still work without it
        }
        listener = new NsdManager.DiscoveryListener() {
            @Override public void onStartDiscoveryFailed(String t, int e) { Log.w(TAG, "discovery failed " + e); }
            @Override public void onStopDiscoveryFailed(String t, int e) { }
            @Override public void onDiscoveryStarted(String t) { }
            @Override public void onDiscoveryStopped(String t) { }
            @Override public void onServiceLost(NsdServiceInfo s) { }
            @Override public void onServiceFound(NsdServiceInfo s) {
                main.post(() -> {
                    toResolve.add(s);
                    resolveNext();
                });
            }
        };
        try {
            nsd.discoverServices(Protocol.NSD_TYPE, NsdManager.PROTOCOL_DNS_SD, listener);
        } catch (Exception e) {
            Log.w(TAG, "discoverServices failed", e);
        }
    }

    void stop() {
        callback = null;
        toResolve.clear();
        if (listener != null) {
            try {
                nsd.stopServiceDiscovery(listener);
            } catch (Exception ignored) {
                // not running
            }
            listener = null;
        }
        try {
            lock.release();
        } catch (Exception ignored) {
            // not held
        }
    }

    /** Android can only resolve one service at a time, so resolve them one after another. */
    @SuppressWarnings("deprecation")
    private void resolveNext() {
        if (resolving || toResolve.isEmpty()) return;
        resolving = true;
        NsdServiceInfo s = toResolve.poll();
        nsd.resolveService(s, new NsdManager.ResolveListener() {
            @Override
            public void onResolveFailed(NsdServiceInfo si, int err) {
                main.post(() -> {
                    resolving = false;
                    resolveNext();
                });
            }

            @Override
            public void onServiceResolved(NsdServiceInfo si) {
                InetAddress host = si.getHost();
                String addr = host != null ? host.getHostAddress() + ":" + si.getPort() : null;
                main.post(() -> {
                    resolving = false;
                    if (addr != null && callback != null) callback.onFound(si.getServiceName(), addr);
                    resolveNext();
                });
            }
        });
    }
}
