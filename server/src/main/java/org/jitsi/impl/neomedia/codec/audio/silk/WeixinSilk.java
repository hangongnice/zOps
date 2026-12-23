package org.jitsi.impl.neomedia.codec.audio.silk;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/** libjitsi 的 SILK 帧解码接口为包级可见。将微信语音转换为 16 kHz 单声道 PCM WAV。 */
public final class WeixinSilk {
    private static final byte[] HEADER = "#!SILK_V3".getBytes(StandardCharsets.US_ASCII);
    private static final int RATE = 16000;

    private WeixinSilk() {}

    public static boolean matches(byte[] audio) {
        int start = audio.length > 0 && audio[0] == 2 ? 1 : 0;
        return audio.length >= start + HEADER.length
            && Arrays.equals(audio, start, start + HEADER.length, HEADER, 0, HEADER.length);
    }

    public static byte[] toWave(byte[] audio) throws IOException {
        if (!matches(audio)) throw new IOException("不是 SILK 语音");
        ByteBuffer input = ByteBuffer.wrap(audio).order(ByteOrder.LITTLE_ENDIAN);
        input.position(HEADER.length + (audio[0] == 2 ? 1 : 0));
        var state = new SKP_Silk_decoder_state();
        var control = new SKP_SILK_SDK_DecControlStruct();
        control.API_sampleRate = RATE;
        if (DecAPI.SKP_Silk_SDK_InitDecoder(state) != 0) throw new IOException("SILK 初始化失败");
        var pcm = new ByteArrayOutputStream();
        short[] samples = new short[960], count = new short[1];
        while (input.remaining() >= 2) {
            int size = input.getShort();
            if (size == -1 && !input.hasRemaining()) break;
            if (size <= 0 || size > input.remaining() || size > Define.MAX_ARITHM_BYTES)
                throw new IOException("SILK 数据包不完整");
            int frames = 0;
            do {
                count[0] = (short) samples.length;
                if (++frames > 5 || DecAPI.SKP_Silk_SDK_Decode(state, control, 0, audio, input.position(),
                        size, samples, 0, count) != 0 || count[0] != RATE / 50)
                    throw new IOException("SILK 帧无效");
                if (pcm.size() + count[0] * 2 > RATE * 2 * 120) throw new IOException("语音超过 120 秒");
                for (int i = 0; i < count[0]; i++) {
                    pcm.write(samples[i]);
                    pcm.write(samples[i] >>> 8);
                }
            } while (control.moreInternalDecoderFrames != 0);
            input.position(input.position() + size);
        }
        if (input.hasRemaining() || pcm.size() == 0) throw new IOException("SILK 语音为空或已截断");
        ByteBuffer wav = ByteBuffer.allocate(44 + pcm.size()).order(ByteOrder.LITTLE_ENDIAN);
        wav.put("RIFF".getBytes(StandardCharsets.US_ASCII)).putInt(36 + pcm.size());
        wav.put("WAVEfmt ".getBytes(StandardCharsets.US_ASCII)).putInt(16).putShort((short) 1).putShort((short) 1);
        wav.putInt(RATE).putInt(RATE * 2).putShort((short) 2).putShort((short) 16);
        wav.put("data".getBytes(StandardCharsets.US_ASCII)).putInt(pcm.size()).put(pcm.toByteArray());
        return wav.array();
    }
}
