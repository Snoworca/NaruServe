package com.snoworca.naruserve.tinyhttpd;

import java.io.IOException;
import java.util.Random;
import java.util.zip.CRC32;

/** Large test content made while it is sent, so nothing of it is stored. */
final class GeneratedBody {

    /** Takes the next {@code len} bytes of the content, the first ones of {@code block}. */
    interface BlockWriter {
        void write(byte[] block, int len) throws IOException;
    }

    private GeneratedBody() {
    }

    /** Hands {@code length} bytes made from {@code seed} to {@code out} block by block and adds them to {@code sent}. */
    static void send(long length, long seed, CRC32 sent, BlockWriter out) throws IOException {
        byte[] block = new byte[1 << 16];
        new Random(seed).nextBytes(block);
        long index = 0;
        for (long left = length; left > 0; index++) {
            int n = (int) Math.min(block.length, left);
            for (int i = 0; i < 8; i++) {
                block[i] = (byte) (index >>> (8 * i)); // no two blocks are equal, so a lost or moved one shows
            }
            sent.update(block, 0, n);
            out.write(block, n);
            left -= n;
        }
    }
}
