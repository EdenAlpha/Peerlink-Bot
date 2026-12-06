# 11.2 match-file streaming feasibility, 6 December 2026

The tested 11.2 resource archive holds 30 files and is 2,142,311,338 bytes.
The entries are stored uncompressed in the ZIP. Its host returned HTTP 206
for requested byte ranges, so an application can fetch a portion without first
downloading the whole archive. The observed GoFile download URL used a guest
cookie; its lifetime, availability and suitability as an application backend
have not been established. Neither the URL nor the cookie is included here.

Ten 1 MiB samples from the large files totaled 10,485,760 bytes. Compressing
each sample independently with zlib level 6 produced 10,482,793 bytes. That
is evidence that ordinary compression did not help these samples; it is not a
full-archive compression benchmark.

An older **11.1.1** lab fixture retained 174,990,422 bytes of measured reads
and produced a 167,265,722-byte ZIP. Its limited match test and its restrictions
are documented in `tests/evidence/headless-rendering-20261116/README.md`.
Those byte ranges are for a different engine and file set; they must not be
used as evidence of how much 11.2 will need.

## Android proxy descriptor test

The isolated APK in this directory exercises the public
[`StorageManager.openProxyFileDescriptor`](https://developer.android.com/reference/android/os/storage/StorageManager#openProxyFileDescriptor(int,%20android.os.ProxyFileDescriptorCallback,%20android.os.Handler))
API. It does not contain or start PeerLink, eFootball, account data, or game
files. It is a research test, not an app feature.

On a disposable Android 15 container, an ordinary app process (UID 10087) read
a synthetic 2,500,000,000-byte virtual file through a proxy descriptor.
Direct `pread` and `dup` plus `pread` returned the expected bytes. One run
served 45,056 bytes in five callbacks. A separate synthetic `mmap` run also
passed and served 176,128 bytes in six callbacks. These are selected test
reads, not measurements of a match's network or storage needs.

The container host lacked SELinux support for the `context` mount option
required by Android's storage daemon. For this disposable container only, the
option was temporarily removed from the daemon's in-memory format string and
then restored. The test application itself ran under its normal app UID. This
is not a test on an unmodified physical phone and does not establish that a
particular phone's storage implementation works.

Reopening a proxy descriptor through a `/proc/self/fd` symlink failed with
`EMFILE`; direct reads and a duplicated descriptor worked. Android's
[FuseAppLoop implementation](https://android.googlesource.com/platform/frameworks/base/+/android12-release/core/java/com/android/internal/os/FuseAppLoop.java)
rejects a second open of the same proxy inode. This rules out using a simple
symlink as a transparent substitute for a game file in this test.

In a further isolated test, a proxy read 4,096 bytes from a real 462,137,792-byte
11.2 match resource inside the remote ZIP. It fetched and checked one 65,536-byte
block, with one HTTP request, using UID 10087. Two cold reads in separate runs
took 310 ms and 313 ms; an immediate repeated read took less than 1 ms, required no new
network request, and returned the same bytes. A read of an unverified block
failed with `EIO` rather than returning fabricated bytes. The expected block
and read digests were separately prepared for this single test window from the
same hosted file. They do not form an authenticated manifest for the whole
archive. No game engine ran in this remote-read test, and these timings do not
predict the user's phone or network.

Inspection of the separately owned 11.2 engine library
(`SHA-256 1549fbfb7d1db03ddf226751396e6e26524de737179c86d16e93e0cb46a498c4`)
shows imports for `open`, `read`, `lseek64`, `mmap`, `fstat`, and `close`.
An implementation would need to connect the engine's actual file opens to
appropriate proxy descriptors and preserve descriptor lifetime and independent
file offsets. The proxy method is not integrated into PeerLink.

Before a match could safely use this approach, it needs authenticated
block-level hashes tied to the verified original files; correct behavior on
missing, corrupt, expired, or unavailable ranges; concurrent read and seek
tests; acceptable prefetching and latency; and coverage of goals, replays,
different squads and full matches. A cold network request on the game thread
could cause the very pauses this project is trying to eliminate. There is no
validated 11.2 download-size estimate or production APK from this experiment.

## Rebuild the isolated test

```sh
bash tools/1120-streaming-lab/build.sh /absolute/output/path /path/to/android-sdk /path/to/jdk
adb install /absolute/output/path/proxy-test.apk
adb shell am instrument -w -r com.peerlink.proxypoc/.ProxyTest
adb shell am instrument -w -r -e try_mmap true com.peerlink.proxypoc/.ProxyTest
```

The optional `remote=true` mode expects an app-private `files/remote-test.json`
with a test URL, cookie, byte offsets, block hashes, and expected read hash.
The mode deletes that private file after reading it. Do not commit credentials
or proprietary resource content. The remote test was run only on Android 15;
other Android versions and phone vendors remain untested.
