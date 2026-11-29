#include <jni.h>
#include <cerrno>
#include <cstdint>
#include <cstring>
#include <netinet/in.h>
#include <sys/socket.h>

extern "C" JNIEXPORT jint JNICALL Java_com_peerlink_app_bot_FerrySocket_prepareAddress(
        JNIEnv *env, jclass, jint fd, jbyteArray ip, jint port, jint scope, jobject output) {
    sockaddr_storage bound{};
    socklen_t size = sizeof(bound);
    auto *storage = static_cast<uint8_t *>(env->GetDirectBufferAddress(output));
    if (!storage || env->GetDirectBufferCapacity(output) < static_cast<jlong>(sizeof(sockaddr_in6)) ||
            getsockname(fd, reinterpret_cast<sockaddr *>(&bound), &size) != 0) return 0;
    jsize length = env->GetArrayLength(ip);
    if (bound.ss_family == AF_INET && length == 4) {
        sockaddr_in dest{};
        dest.sin_family = AF_INET;
        dest.sin_port = htons(port);
        env->GetByteArrayRegion(ip, 0, length, reinterpret_cast<jbyte *>(&dest.sin_addr));
        memcpy(storage, &dest, sizeof(dest));
        return sizeof(dest);
    }
    if (bound.ss_family != AF_INET6 || (length != 4 && length != 16)) return 0;
    sockaddr_in6 dest{};
    dest.sin6_family = AF_INET6;
    dest.sin6_port = htons(port);
    uint8_t *bytes = dest.sin6_addr.s6_addr;
    if (length == 4) {
        bytes[10] = bytes[11] = 0xff;
        bytes += 12;
    } else {
        dest.sin6_scope_id = scope;
    }
    env->GetByteArrayRegion(ip, 0, length, reinterpret_cast<jbyte *>(bytes));
    memcpy(storage, &dest, sizeof(dest));
    return sizeof(dest);
}

extern "C" JNIEXPORT jint JNICALL Java_com_peerlink_app_bot_FerrySocket_sendNow(
        JNIEnv *env, jclass, jint fd, jobject buffer, jint offset, jint length, jobject destination, jint size) {
    auto *data = static_cast<const uint8_t *>(env->GetDirectBufferAddress(buffer));
    auto *address = static_cast<const sockaddr *>(env->GetDirectBufferAddress(destination));
    if (!data || !address || offset < 0 || length < 0 ||
            static_cast<jlong>(offset) + length > env->GetDirectBufferCapacity(buffer) ||
            (size != sizeof(sockaddr_in) && size != sizeof(sockaddr_in6)) ||
            size > env->GetDirectBufferCapacity(destination)) return -EINVAL;
    ssize_t sent = sendto(fd, data + offset, length, MSG_DONTWAIT, address, size);
    return sent < 0 ? -errno : static_cast<jint>(sent);
}
