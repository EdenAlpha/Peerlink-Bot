"""Verify local native client layouts in the pinned 11.1.1 and 11.2.0 ELF files.

Usage: python3 verify_native_client_layout.py LIBUE4_11_1_1 LIBUE4_11_2_0
Uses the standard library and never executes the engine or opens a socket.
"""
import hashlib
from pathlib import Path
import struct
import sys

if not __debug__:
    raise RuntimeError("Run this validation without Python's -O flag")


class Binary:
    def __init__(self, filename):
        self.file = Path(filename).open("rb")
        self.sha256 = hashlib.file_digest(self.file, "sha256").hexdigest()
        self.file.seek(0)
        header = struct.unpack("<16sHHIQQQIHHHHHH", self.file.read(64))
        assert header[0].startswith(b"\x7fELF\x02\x01") and header[2] == 183
        self.file.seek(header[5])
        self.loads = [
            segment for segment in struct.iter_unpack("<IIQQQQQQ", self.file.read(56 * header[10]))
            if segment[0] == 1
        ]
        self.file.seek(header[6])
        self.sections = list(struct.iter_unpack("<IIQQQQIIQQ", self.file.read(64 * header[12])))

    def words(self, address, length):
        _, _, offset, vaddr, _, _, _, _ = next(
            s for s in self.loads if s[3] <= address and address + 4 * length <= s[3] + s[5]
        )
        self.file.seek(offset + address - vaddr)
        return struct.unpack(f"<{length}I", self.file.read(4 * length))

    def relative_relocation(self, wanted):
        section = next(s for s in self.sections if s[1] in (0x60000002, 0x6ffffffa))
        self.file.seek(section[4])
        data = self.file.read(section[5])
        assert data.startswith(b"APS2")
        pos = 4

        def sleb():
            nonlocal pos
            out = shift = 0
            while True:
                octet = data[pos]
                pos += 1
                out |= (octet & 127) << shift
                shift += 7
                if octet < 128:
                    return out - ((1 << shift) if octet & 64 else 0)

        remaining, offset = sleb(), sleb()
        addend = 0
        while remaining:
            count, flags = sleb(), sleb()
            assert 0 < count <= remaining
            group_offset = sleb() if flags & 2 else None
            group_info = sleb() if flags & 1 else None
            group_addend = sleb() if flags & 8 and flags & 4 else None
            for _ in range(count):
                offset += sleb() if group_offset is None else group_offset
                info = sleb() if group_info is None else group_info
                addend = addend + (sleb() if group_addend is None else group_addend) if flags & 8 else 0
                if offset == wanted:
                    assert info == 1027  # R_AARCH64_RELATIVE
                    return addend
            remaining -= count
        raise AssertionError(f"No relocation at {wanted:#x}")


def global_address(pc, adrp, access):
    assert adrp & 0x9f000000 == 0x90000000
    assert (access >> 5) & 31 == adrp & 31
    offset = (((adrp >> 5) & 0x7ffff) << 2) | ((adrp >> 29) & 3)
    offset -= (1 << 21) if offset & (1 << 20) else 0
    return (pc & ~0xfff) + (offset << 12) + (((access >> 10) & 4095) << (access >> 30))


def adrp_add_address(pc, adrp, add):
    assert adrp & 0x9f000000 == 0x90000000
    assert add & 0xffc00000 == 0x91000000
    assert (add & 31) == (adrp & 31) == ((add >> 5) & 31)
    pages = (((adrp >> 5) & 0x7ffff) << 2) | ((adrp >> 29) & 3)
    pages -= (1 << 21) if pages & (1 << 20) else 0
    return (pc & ~0xfff) + (pages << 12) + ((add >> 10) & 4095)


def branch_target(pc, instruction):
    assert instruction & 0xfc000000 == 0x94000000  # bl
    immediate = instruction & 0x03ffffff
    immediate -= (1 << 26) if immediate & (1 << 25) else 0
    return pc + 4 * immediate


def verify_server_callback(binary, version, service, protocol, online, slowdown, constructor):
    # Independently check the original engine's callback, including which
    # service receives each parser and where it stores the revision flag.
    # Check the model guard against its allocation-and-publish function too.
    if version == "11.1.1":
        callback, model_pc, model_slot = 0x773d85c, 0x7a1d3a8, 0xa5bb188
        service_pc, fields_pc = 0x773d894, 0x773d8ac
        protocol_pc, online_pc, revision_pc = 0x773d8e4, 0x773d938, 0x773d9d0
        slowdown_pc, clear_pc, append_pc = 0x773dce4, 0x773dcec, 0x773dd30
        clear, append = 0x7abf708, 0x7abf788
    else:
        callback, model_pc, model_slot = 0x78b51b4, 0x7bcc8c4, 0xa877750
        service_pc, fields_pc = 0x78b51ec, 0x78b5204
        protocol_pc, online_pc, revision_pc = 0x78b523c, 0x78b5290, 0x78b5328
        slowdown_pc, clear_pc, append_pc = 0x78b563c, 0x78b5644, 0x78b5688
        clear, append = 0x7c7d94c, 0x7c7d9cc
    for pc, target in ((service_pc, service), (protocol_pc, protocol), (online_pc, online),
                       (slowdown_pc, slowdown), (clear_pc, clear), (append_pc, append)):
        assert branch_target(pc, binary.words(pc, 1)[0]) == target
    assert binary.words(fields_pc, 1) == (0xa9415813,)  # config x19, report x22
    assert binary.words(protocol_pc - 4, 1) == (0xaa1603e0,)  # parser receives report
    assert binary.words(online_pc - 4, 1) == (0xaa1303e0,)  # parser receives config
    assert binary.words(revision_pc, 1) == (0x39137268,)  # config[0x4dc] = w8
    assert binary.words(clear, 3) == (0xf9400408, 0xf9000808, 0xd65f03c0)
    assert binary.words(append + 0x14, 1) == (0xa941200c,)  # vector end/capacity
    adrp, load = binary.words(model_pc, 2)
    assert global_address(model_pc, adrp, load) == model_slot
    assert global_address(model_pc, adrp, binary.words(model_pc + 0x2c, 1)[0]) == model_slot
    callback_words = binary.words(callback, 0x500 // 4)
    assert any((word & 0xfc000000 == 0x94000000 and
                branch_target(callback + 4 * i, word) == constructor)
               for i, word in enumerate(callback_words))


def verify(binary, version):
    profiles = {
        "11.1.1": (
            "2cea0c85344d7d7f295aea1c2353621f02db78dbccd888a0a21a0508ac330659",
            0x7db92d8, 0x7db973c, 0xa5d5c20, 0x7e02524, 0xa5d95d8, 0x7e0afbc, 0xa5d9cd0,
            0x7e02878, 0x9931ab8, 0x7dfdcf8, 0x7db9774, 0x7e14a5c, 0x7e16e6c,
            0x7e1d0fc, 0x7e168a8, 0x7abd550,
        ),
        "11.2.0": (
            "1549fbfb7d1db03ddf226751396e6e26524de737179c86d16e93e0cb46a498c4",
            0x7f77cf8, 0x7f7815c, 0xa892890, 0x7fc0f44, 0xa896248, 0x7fc99b8, 0xa896940,
            0x7fc1298, 0x9bce008, 0x7fbc718, 0x7f78194, 0x7fd3434, 0x7fd58c0,
            0x7fdbb50, 0x7fd52f4, 0x7c7b79c,
        ),
    }
    digest, mode_write, mode_gate, mode_slot, client, client_slot, service, service_slot, start, \
        uid_slot, uid, uid_dispatch, clock, timeouts, protocol, online, slowdown = profiles[version]
    if binary.sha256 != digest:
        raise ValueError(f"Engine bytes do not match pinned {version}")
    store = binary.words(mode_write, 3)
    gate = binary.words(mode_gate, 5)
    assert global_address(mode_write, store[0], store[2]) == mode_slot
    assert global_address(mode_gate, gate[0], gate[2]) == mode_slot
    assert gate[1] == 0x2a0103f3 and gate[3:] == (0x71000d1f, 0x54000100)
    for getter, slot in ((client, client_slot), (service, service_slot)):
        code = binary.words(getter, 3)
        assert global_address(getter, *code[:2]) == slot and code[2] == 0xd65f03c0
    assert binary.words(start + 20, 6) == (0xaa0003f3, 0x9134a000, 0x2a0403f8,
                                           0x2a0303f6, 0x2a0203f4, 0x2a0103f5)
    assert binary.words(start + 0x3c, 5) == (0x3922d678, 0x3100051f, 0x39364937, 0x540000e1, 0x120002a1)
    assert binary.words(start + 0x6c, 1) == (0x120002e0,)
    assert binary.words(uid_dispatch, 6) == (0xf9400008, 0xf9402102, 0x2a1303e1,
                                             0xf9400bf3, 0xa8c27bfd, 0xd61f0040)
    assert binary.relative_relocation(uid_slot) == uid
    assert binary.words(uid + 0x30, 1) == (0xb9094801,)  # str w1, [x0, #0x948]
    assert binary.words(clock, 1) == (0xaa0103f3,) and binary.words(clock + 12, 1) == (0xf9000293,)
    assert binary.words(timeouts, 2) == (0x911be000, 0xd65f03c0)
    assert binary.words(protocol, 6) == (0xa9be7bfd, 0xa9014ff4, 0x910003fd, 0xaa0003f4, 0x91002000, 0xaa0103f3)
    assert binary.words(online + 32, 5) == (0x39400028, 0xf9400429, 0xd341fd0a, 0x7200011f, 0x9a890153)
    assert binary.words(slowdown, 2) == (0x91002000, 0xd65f03c0)
    discovery_getter, override, default, constructor, destructor = (
        (0x7e45354, 0xa5da978, 0xa5da9f0, 0x2f3877c, 0x2f376d4)
        if version == "11.1.1" else
        (0x8004030, 0xa897618, 0xa897690, 0x2f8378c, 0x2f826e4)
    )
    discovery = binary.words(discovery_getter, 25)
    assert adrp_add_address(discovery_getter, *discovery[:2]) == override
    assert adrp_add_address(discovery_getter + 8, *discovery[2:4]) == default
    branch = discovery[-1]
    assert branch & 0xfc000000 == 0x14000000
    immediate = branch & 0x03ffffff
    immediate -= (1 << 26) if immediate & (1 << 25) else 0
    assert discovery_getter + 0x60 + 4 * immediate == constructor
    assert binary.words(constructor, 4) == (0xa9bb7bfd, 0xa90167fa, 0xa9025ff8, 0xa90357f6)
    assert binary.words(destructor, 4) == (0xb4000040, 0x140000b0, 0xd65f03c0, 0x14000109)
    # The game publishes the online model's error byte from its own helper;
    # the lab's -201 means that byte became nonzero, not that a crash was seen.
    error_update, ready_helper, error_helper = (
        (0x7a1ee00, 0x7cfb7e8, 0x7cfb814) if version == "11.1.1" else
        (0x7bce31c, 0x7eba1c8, 0x7eba1f4)
    )
    assert binary.words(error_update, 4) == (0xf9442400, 0xf100001f, 0x9a9403e8, 0xb4000308)
    assert branch_target(error_update + 0x10, binary.words(error_update + 0x10, 1)[0]) == ready_helper
    assert binary.words(error_update + 0x14, 3) == (0x12000008, 0xf9442660, 0x391fc668)
    assert branch_target(error_update + 0x20, binary.words(error_update + 0x20, 1)[0]) == error_helper
    assert binary.words(error_update + 0x24, 3) == (0x12000008, 0x391fca68, 0x37000260)
    verify_server_callback(binary, version, service, protocol, online, slowdown, constructor)
    print(f"{version}: hash, startup globals, five-argument start, UID vtable/field and settings fingerprints pass")


if __name__ == "__main__":
    old, new = (Binary(path) for path in sys.argv[1:])
    verify(old, "11.1.1")
    verify(new, "11.2.0")
    for binary, wrong_version in ((old, "11.2.0"), (new, "11.1.1")):
        try:
            verify(binary, wrong_version)
        except ValueError:
            continue
        raise AssertionError(f"Incorrectly accepted binary as {wrong_version}")
    print("Both mismatched engine versions rejected.")
