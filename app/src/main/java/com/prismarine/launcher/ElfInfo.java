package com.prismarine.launcher;

import java.io.File;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Parser ELF kecil: baca DT_NEEDED dan tag dynamic (relokasi, init) dari file .so. */
public final class ElfInfo {
    public final List<String> needed = new ArrayList<>();
    public final Map<Long, Long> tags = new LinkedHashMap<>();
    public boolean is64;

    public boolean has(long tag) { return tags.containsKey(tag); }

    public String summary() {
        return "ELF" + (is64 ? "64" : "32")
                + " NEEDED=" + needed
                + " REL=" + has(17) + " JMPREL=" + has(23) + " TEXTREL=" + has(22)
                + " RELR=" + has(36) + " ANDROID_RELR=" + has(0x6FFFE000L)
                + " ANDROID_REL=" + has(0x6000000FL)
                + " INIT=" + has(12) + " INIT_ARRAY=" + has(25)
                + " INIT_ARRAYSZ=" + tags.get(27L);
    }

    private static long u(ByteBuffer b, int pos, boolean is64) {
        return is64 ? b.getLong(pos) : (b.getInt(pos) & 0xFFFFFFFFL);
    }

    /** Return null kalau bukan ELF / gagal dibaca. */
    public static ElfInfo read(File f) {
        try (RandomAccessFile raf = new RandomAccessFile(f, "r")) {
            byte[] h = new byte[64];
            raf.readFully(h);
            if (h[0] != 0x7f || h[1] != 'E' || h[2] != 'L' || h[3] != 'F') return null;
            ElfInfo info = new ElfInfo();
            info.is64 = h[4] == 2;
            boolean is64 = info.is64;
            ByteBuffer hb = ByteBuffer.wrap(h).order(ByteOrder.LITTLE_ENDIAN);
            long phoff = is64 ? hb.getLong(0x20) : (hb.getInt(0x1C) & 0xFFFFFFFFL);
            int phentsize = hb.getShort(is64 ? 0x36 : 0x2A) & 0xFFFF;
            int phnum = hb.getShort(is64 ? 0x38 : 0x2C) & 0xFFFF;

            byte[] pt = new byte[phentsize * phnum];
            raf.seek(phoff);
            raf.readFully(pt);
            ByteBuffer pb = ByteBuffer.wrap(pt).order(ByteOrder.LITTLE_ENDIAN);

            List<long[]> loads = new ArrayList<>(); // vaddr, offset, filesz
            long dynOff = -1, dynSz = 0;
            for (int i = 0; i < phnum; i++) {
                int o = i * phentsize;
                int type = pb.getInt(o);
                long off, vaddr, filesz;
                if (is64) {
                    off = pb.getLong(o + 8); vaddr = pb.getLong(o + 16); filesz = pb.getLong(o + 32);
                } else {
                    off = u(pb, o + 4, false); vaddr = u(pb, o + 8, false); filesz = u(pb, o + 16, false);
                }
                if (type == 1) loads.add(new long[]{vaddr, off, filesz});
                else if (type == 2) { dynOff = off; dynSz = filesz; }
            }
            if (dynOff < 0) return info;

            byte[] dyn = new byte[(int) dynSz];
            raf.seek(dynOff);
            raf.readFully(dyn);
            ByteBuffer db = ByteBuffer.wrap(dyn).order(ByteOrder.LITTLE_ENDIAN);
            int esz = is64 ? 16 : 8;
            List<Long> neededOffs = new ArrayList<>();
            long strtab = 0;
            for (int o = 0; o + esz <= dyn.length; o += esz) {
                long tag = is64 ? db.getLong(o) : db.getInt(o);
                long val = u(db, o + (is64 ? 8 : 4), is64);
                if (tag == 0) break;
                if (tag == 1) neededOffs.add(val);
                else {
                    info.tags.put(tag, val);
                    if (tag == 5) strtab = val;
                }
            }
            long strOff = -1;
            for (long[] l : loads) {
                if (strtab >= l[0] && strtab < l[0] + l[2]) { strOff = l[1] + (strtab - l[0]); break; }
            }
            if (strOff < 0) return info;
            for (long no : neededOffs) {
                raf.seek(strOff + no);
                StringBuilder sb = new StringBuilder();
                int c;
                while ((c = raf.read()) > 0) sb.append((char) c);
                info.needed.add(sb.toString());
            }
            return info;
        } catch (Throwable t) {
            return null;
        }
    }
}
