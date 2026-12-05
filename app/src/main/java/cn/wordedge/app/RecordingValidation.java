package cn.wordedge.app;

import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.os.SystemClock;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

final class RecordingValidation {
    private RecordingValidation() {}

    static void copy(InputStream input, File output, RecordingCatalog.Clip clip) throws IOException {
        MessageDigest hash = sha1();
        byte[] buffer = new byte[16384];
        long count = 0;
        try (FileOutputStream stream = new FileOutputStream(output)) {
            int read;
            while ((read = input.read(buffer)) != -1) {
                count += read;
                if (count > clip.bytes()) throw new IOException("Recording is larger than indexed");
                hash.update(buffer, 0, read);
                stream.write(buffer, 0, read);
            }
            if (count != clip.bytes() || !clip.id().equals(hex(hash.digest()))) {
                throw new IOException("Recording content does not match the index");
            }
            stream.getFD().sync();
        }
        decode(output);
    }

    static boolean matches(InputStream input, RecordingCatalog.Clip clip) throws IOException {
        MessageDigest hash = sha1();
        byte[] buffer = new byte[16384];
        long count = 0;
        int read;
        while ((read = input.read(buffer)) != -1) {
            count += read;
            if (count > clip.bytes()) return false;
            hash.update(buffer, 0, read);
        }
        return count == clip.bytes() && clip.id().equals(hex(hash.digest()));
    }

    private static MessageDigest sha1() {
        try {
            return MessageDigest.getInstance("SHA-1");
        } catch (NoSuchAlgorithmException error) {
            throw new AssertionError(error);
        }
    }

    private static String hex(byte[] value) {
        StringBuilder result = new StringBuilder(value.length * 2);
        for (byte next : value) {
            result.append(Character.forDigit((next >>> 4) & 15, 16)).append(Character.forDigit(next & 15, 16));
        }
        return result.toString();
    }

    private static void decode(File file) throws IOException {
        MediaExtractor extractor = new MediaExtractor();
        MediaCodec decoder = null;
        try {
            extractor.setDataSource(file.getAbsolutePath());
            for (int index = 0; index < extractor.getTrackCount(); index++) {
                MediaFormat format = extractor.getTrackFormat(index);
                String mime = format.getString(MediaFormat.KEY_MIME);
                if (mime == null || !mime.startsWith("audio/")) continue;
                extractor.selectTrack(index);
                decoder = MediaCodec.createDecoderByType(mime);
                decoder.configure(format, null, null, 0);
                decoder.start();
                if (decodesFrame(extractor, decoder)) return;
                break;
            }
            throw new IOException("No decodable audio frame");
        } catch (RuntimeException error) {
            throw new IOException("Invalid audio container", error);
        } finally {
            if (decoder != null) decoder.release();
            extractor.release();
        }
    }

    private static boolean decodesFrame(MediaExtractor extractor, MediaCodec decoder) {
        long deadline = SystemClock.elapsedRealtime() + 1800;
        MediaCodec.BufferInfo output = new MediaCodec.BufferInfo();
        boolean ended = false;
        while (SystemClock.elapsedRealtime() < deadline) {
            int input = ended ? -1 : decoder.dequeueInputBuffer(10000);
            if (input >= 0) {
                ByteBuffer buffer = decoder.getInputBuffer(input);
                if (buffer == null) return false;
                int bytes = extractor.readSampleData(buffer, 0);
                if (bytes < 0) {
                    decoder.queueInputBuffer(input, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                    ended = true;
                } else {
                    decoder.queueInputBuffer(input, 0, bytes, Math.max(0, extractor.getSampleTime()), 0);
                    extractor.advance();
                }
            }
            int result = decoder.dequeueOutputBuffer(output, 10000);
            if (result >= 0) {
                decoder.releaseOutputBuffer(result, false);
                if (output.size > 0) return true;
                if ((output.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) return false;
            }
        }
        return false;
    }
}
