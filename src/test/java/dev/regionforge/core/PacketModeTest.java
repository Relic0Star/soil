package dev.regionforge.core;

import java.io.ByteArrayOutputStream;
import java.util.Arrays;
import java.util.Random;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

final class PacketModeTest {
    private int checks;
    private void check(boolean ok) {
        if (!ok) throw new AssertionError("compressed stream check " + checks);
        checks++;
    }
    private static byte[] encode(Deflater zipper, byte[] original) {
        var out = new ByteArrayOutputStream();
        var buffer = new byte[8192];
        zipper.setInput(original);
        zipper.finish();
        for (int pass=0; !zipper.finished(); pass++) {
            if (pass > original.length / buffer.length + 16) throw new AssertionError("stalled compressor");
            int n = zipper.deflate(buffer);
            out.write(buffer,0,n);
        }
        zipper.reset();
        return out.toByteArray();
    }
    int run() throws DataFormatException {
        for (int size : new int[]{0,1,255,256,8191,8192,8193,16384,524288,524289,1048576}) {
            check(PacketMode.fast(true,size,256) == (size >= 8192 && size <= 524288));
            check(!PacketMode.fast(false,size,256));
            check(!PacketMode.fast(true,size,-1));
            check(!PacketMode.fast(true,size,size+1));
        }
        for (int channel=0;channel<4;channel++) {
            var random = new Random(1737+channel);
            var output = new Deflater();
            var expected = new Deflater();
            var input = new Inflater();
            boolean wasFast = false;
            try {
                for (int i=0;i<150;i++) {
                    int length = switch (i%10) {
                        case 0 -> 8192;
                        case 2 -> 8191;
                        case 3 -> 256;
                        case 6 -> 524288;
                        case 7 -> 524289;
                        default -> 4096+random.nextInt(49152);
                    };
                    byte[] raw=new byte[length];
                    if ((i&1)!=0) random.nextBytes(raw);
                    else for (int j=0;j<length;j+=157) raw[j]=(byte)random.nextInt();
                    boolean fast=PacketMode.fast(i%5!=1,length,256);
                    if (fast!=wasFast) PacketMode.apply(output,fast);
                    byte[] data=encode(output,raw);
                    // An independently constructed fresh compressor is the reference.
                    expected.end();
                    expected=new Deflater(fast?Deflater.BEST_SPEED:Deflater.DEFAULT_COMPRESSION);
                    check(Arrays.equals(encode(expected,raw),data));
                    input.setInput(data);
                    byte[] restored=new byte[length+1];
                    check(input.inflate(restored)==length);
                    check(input.finished() && input.getRemaining()==0);
                    check(Arrays.mismatch(raw,0,length,restored,0,length)==-1);
                    input.reset();
                    wasFast=fast;
                }
            } finally {
                output.end();
                input.end();
                expected.end();
            }
        }
        return checks;
    }
}
