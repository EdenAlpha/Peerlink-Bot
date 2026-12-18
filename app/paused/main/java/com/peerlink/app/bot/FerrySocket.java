package com.peerlink.app.bot;

import android.os.Build;
import android.os.ParcelFileDescriptor;
import android.system.OsConstants;
import java.io.Closeable;
import java.io.IOException;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.DatagramChannel;

/** Receives on a bound channel and sends direct match packets on the same UDP socket. */
final class FerrySocket implements Closeable {
    final DatagramChannel channel;
    private ParcelFileDescriptor direct;
    private final ByteBuffer address;
    private InetSocketAddress peer;
    private int addressLength;

    private static final boolean nativeAvailable;
    static {
        boolean loaded;
        try {
            System.loadLibrary("peerlinkbackend");
            loaded = true;
        } catch (LinkageError e) {
            loaded = false;
        }
        nativeAvailable = loaded;
    }

    FerrySocket(DatagramChannel channel, boolean directRoute) {
        this.channel = channel;
        // Q and later give the caller a duplicate that it owns.
        boolean supported = directRoute && nativeAvailable && Build.VERSION.SDK_INT >= 29;
        address = supported ? ByteBuffer.allocateDirect(128) : null; // sockaddr_storage on Android
        if (supported) {
            try {
                direct = ParcelFileDescriptor.fromDatagramSocket(channel.socket());
            } catch (RuntimeException ignored) { }
        }
    }

    synchronized boolean hasDirectSender() { return direct != null; }
    boolean isOpen() { return channel.isOpen(); }
    int getLocalPort() { return channel.socket().getLocalPort(); }

    int sendDirect(ByteBuffer bytes, InetSocketAddress target) throws IOException {
        // PeerLink can close the room concurrently. Hold the descriptor and its cached
        // destination only for the nonblocking attempt. Let the channel handle backpressure.
        if (!channel.isOpen() || Thread.currentThread().isInterrupted()) return channel.send(bytes, target);
        synchronized (this) {
            if (direct != null && bytes.isDirect() && !target.isUnresolved()) {
                int fd = direct.getFd();
                if (target != peer && !target.equals(peer)) {
                    InetAddress ip = target.getAddress();
                    int scope = ip instanceof Inet6Address ? ((Inet6Address)ip).getScopeId() : 0;
                    addressLength = prepareAddress(fd, ip.getAddress(), target.getPort(), scope, address);
                    peer = target;
                }
                if (addressLength > 0) {
                    int position = bytes.position();
                    int sent = sendNow(fd, bytes, position, bytes.remaining(), address, addressLength);
                    if (sent >= 0) {
                        bytes.position(position + sent);
                        return sent;
                    }
                    if (sent == -OsConstants.EAFNOSUPPORT || sent == -OsConstants.EINVAL || sent == -OsConstants.ENOSYS) {
                        addressLength = 0;
                    }
                }
            }
        }
        return channel.send(bytes, target);
    }

    private static native int prepareAddress(int fd, byte[] ip, int port, int scope, ByteBuffer output);
    private static native int sendNow(int fd, ByteBuffer data, int offset, int length, ByteBuffer address, int addressLength);

    @Override public void close() throws IOException {
        try {
            synchronized (this) {
                if (direct != null) {
                    try { direct.close(); } finally { direct = null; }
                }
            }
        } finally {
            channel.close();
        }
    }
}
