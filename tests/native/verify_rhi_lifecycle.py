"""Verify both engine builds keep Null RHI mode separate from RHI initialization.

Usage:
    python verify_rhi_lifecycle.py LIBUE4_11_1_1 LIBUE4_11_2_0 NULL_UI_GUARD_CPP

Requires pyelftools. It only reads the pinned files and never executes game code.
"""
import hashlib
from pathlib import Path
import re
import struct
import sys

from elftools.elf.elffile import ELFFile


class Binary:
    def __init__(self, path, digest):
        self.stream = path.open("rb")
        assert hashlib.file_digest(self.stream, "sha256").hexdigest() == digest, path
        self.stream.seek(0)
        self.elf = ELFFile(self.stream)
        self.loads = [dict(segment.header) for segment in self.elf.iter_segments()
                      if segment["p_type"] == "PT_LOAD"]
        self.relocations = self.relative_relocations()

    def words(self, addr, count):
        span = 4 * count
        segment = next(segment for segment in self.loads
                       if segment["p_vaddr"] <= addr
                       and addr + span <= segment["p_vaddr"] + segment["p_filesz"])
        self.stream.seek(segment["p_offset"] + addr - segment["p_vaddr"])
        return struct.unpack("<" + "I" * count, self.stream.read(span))

    def relative_relocations(self):
        data = self.elf.get_section_by_name(".rela.dyn").data()
        assert data[:4] == b"APS2"
        pos = 4

        def sleb128():
            nonlocal pos
            result = 0
            shift = 0
            while True:
                octet = data[pos]
                pos += 1
                result |= (octet & 127) << shift
                shift += 7
                if octet < 128:
                    return result - ((1 << shift) if octet & 64 else 0)

        remaining, offset = sleb128(), sleb128()
        addend = 0
        output = {}
        while remaining:
            size, group = sleb128(), sleb128()
            assert 0 < size <= remaining
            common_offset = sleb128() if group & 2 else None
            common_info = sleb128() if group & 1 else None
            common_addend = sleb128() if group & 8 and group & 4 else None
            for _ in range(size):
                offset += sleb128() if common_offset is None else common_offset
                info = sleb128() if common_info is None else common_info
                if group & 8:
                    addend += sleb128() if common_addend is None else common_addend
                else:
                    addend = 0
                if info == 1027:  # R_AARCH64_RELATIVE
                    output[offset] = addend
            remaining -= size
        assert pos == len(data)
        return output


def got_address(adrp_pc, adrp, ldr):
    assert adrp & 0x9F000000 == 0x90000000
    assert ldr & 0xFFC00000 == 0xF9400000
    reg = adrp & 31
    assert ((ldr >> 5) & 31) == reg == (ldr & 31)
    page_offset = (((adrp >> 5) & 0x7FFFF) << 2) | ((adrp >> 29) & 3)
    if page_offset & (1 << 20):
        page_offset -= 1 << 21
    return (adrp_pc & ~0xfff) + (page_offset << 12) + (((ldr >> 10) & 4095) * 8)


def verify_binary(binary, *, null_write, init_write, init_read, null_slot, init_slot,
                  null_address, init_address, null_prefix, init_prefix, read_prefix):
    null_instructions = binary.words(null_write, 10)
    init_instructions = binary.words(init_write, 4)
    init_read_instructions = binary.words(init_read, 19)
    assert null_instructions[:5] == null_prefix
    assert null_instructions[8] == 0xF90013FF
    assert null_instructions[9] == 0x39000117  # strb w23, [x8]
    assert init_instructions[:3] == init_prefix
    assert init_instructions[3] == 0x39000114  # strb w20, [x8]
    assert init_read_instructions[:4] == read_prefix
    assert init_read_instructions[5:7] == (0x39400128, 0x340001E8)  # ldrb; cbz skip init
    assert init_read_instructions[11:19] == (
        0xF9400268, 0xAA1303E0, 0xF9400908, 0xD63F0100,  # call InitDynamicRHI
        0xF9400268, 0xAA1303E0, 0xF9401108, 0xD63F0100,  # call InitRHI
    )
    assert got_address(null_write, null_instructions[0], null_instructions[4]) == null_slot
    assert got_address(init_write + 4, init_instructions[1], init_instructions[2]) == init_slot
    assert got_address(init_read + 4, init_read_instructions[1], init_read_instructions[3]) == init_slot
    assert null_slot != init_slot and null_address != init_address
    assert binary.relocations[null_slot] == null_address
    assert binary.relocations[init_slot] == init_address


def source_profiles(source):
    declarations = re.search(r"struct RhiProfile\s*\{([^}]+)\}", source).group(1)
    names = []
    for line in declarations.split(";"):
        line = line.strip()
        if line:
            names.extend(value.strip() for value in line.split(maxsplit=1)[1].split(","))
    profiles = {}
    for version in ("1111", "1120"):
        values = re.search(r"\bkRhi" + version + r"\s*\{([^}]+)\}", source).group(1)
        addresses = [int(value.strip(), 0) for value in values.split(",") if value.strip()]
        assert len(names) == len(addresses)
        profiles[version] = dict(zip(names, addresses))
    return profiles


def verify_source(source):
    profiles = source_profiles(source)
    assert profiles["1111"]["null_flag_slot"] == 0x99E4E50
    assert profiles["1120"]["null_flag_slot"] == 0x9C82928
    init = re.search(r"constexpr Address kRhiInitializedSlot1120\s*=\s*(0x[0-9a-fA-F]+);", source)
    assert init and int(init.group(1), 16) == 0x9C82C18
    assert profiles["1120"]["null_flag_slot"] != int(init.group(1), 16)
    assert "Address initialized = updated ? pointer(kRhiInitializedSlot1120) : 0;" in source
    assert "(!updated || *reinterpret_cast<uint8_t *>(initialized) == 1)" in source
    assert "if (!initialized || *reinterpret_cast<uint8_t *>(initialized) != 1) return false;" in source
    assert not re.search(r"\*reinterpret_cast<uint8_t\s*\*>\(initialized\)\s*=(?!=)", source), (
        "RHI initialization must stay owned by the engine"
    )


if __name__ == "__main__":
    old = Binary(Path(sys.argv[1]), "2cea0c85344d7d7f295aea1c2353621f02db78dbccd888a0a21a0508ac330659")
    new = Binary(Path(sys.argv[2]), "1549fbfb7d1db03ddf226751396e6e26524de737179c86d16e93e0cb46a498c4")
    verify_binary(old, null_write=0x496A8B4, init_write=0x4965F30, init_read=0x49F1FD8,
                  null_slot=0x99E4E50, init_slot=0x99E5140, null_address=0xA013EAC,
                  init_address=0xA013E0C,
                  null_prefix=(0xD00283C8, 0xD00283E9, 0xF90017FF, 0x52800181, 0xF9472908),
                  init_prefix=(0x94022F93, 0x90028408, 0xF940A108),
                  read_prefix=(0xF002B208, 0x90027FA9, 0xF9431108, 0xF940A129))
    verify_binary(new, null_write=0x4ABD214, init_write=0x4AB8890, init_read=0x4B44938,
                  null_slot=0x9C82928, init_slot=0x9C82C18, null_address=0xA2CEBEC,
                  init_address=0xA2CEB4C,
                  null_prefix=(0xB0028E28, 0xB0028E49, 0xF90017FF, 0x52800181, 0xF9449508),
                  init_prefix=(0x94022F93, 0xD0028E48, 0xF9460D08),
                  read_prefix=(0xF002BD48, 0xD00289E9, 0xF941B108, 0xF9460D29))
    verify_source(Path(sys.argv[3]).read_text())
    print("Both binaries and the PeerLink profile keep Null RHI mode separate from RHI initialization.")
