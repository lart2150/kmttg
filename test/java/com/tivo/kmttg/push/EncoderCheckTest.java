package com.tivo.kmttg.push;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;

/** Which encoders are offered, with a made-up ffmpeg. */
class EncoderCheckTest {
   private static final String[] NEW = {"Encoders:", " V..... = Video", " ------",
      " V....D libx264              libx264 H.264 / AVC / MPEG-4 AVC / MPEG-4 part 10 (codec h264)",
      " V....D libx264rgb           libx264 H.264 / AVC / MPEG-4 AVC / MPEG-4 part 10 RGB (codec h264)",
      " V....D h264_amf             AMD AMF H.264 Encoder (codec h264)",
      " V....D h264_nvenc           NVIDIA NVENC H.264 encoder (codec h264)",
      " V..... h264_qsv             H.264 / AVC / MPEG-4 AVC / MPEG-4 part 10 (Intel Quick Sync Video acceleration) (codec h264)",
      " V....D libx265              libx265 H.265 / HEVC (codec hevc)",
      " V....D hevc_amf             AMD AMF HEVC encoder (codec hevc)",
      " V....D hevc_nvenc           NVIDIA NVENC hevc encoder (codec hevc)"};

   private final List<String> tested = new ArrayList<String>();

   private List<Encoder> check(String[] listing, String works, long bytes) {
      return EncoderCheck.check("ffmpeg", (command, text) -> {
         if (command.contains("-encoders")) {
            text.addAll(Arrays.asList(listing));
            return 0;
         }
         String name = command.get(command.indexOf("-c:v") + 1);
         tested.add(name);
         return name.endsWith(works) ? bytes : -1;
      });
   }

   @Test void onlyHardwareThatIsThere() {
      assertEquals(Arrays.asList(Encoder.X264, Encoder.AMF_H264, Encoder.AMF_HEVC), check(NEW, "_amf", 600000));
      assertEquals(Arrays.asList("h264_nvenc", "h264_qsv", "h264_amf", "libx265", "hevc_nvenc", "hevc_amf"), tested, "only what is listed, one by one");
      assertEquals(Arrays.asList(Encoder.X264, Encoder.X265), check(NEW, "libx265", 600000));
      assertEquals(Arrays.asList(Encoder.X264), check(NEW, "nothing", 600000));
   }

   @Test void notIfItIgnoresTheLimitOrGivesNothing() {
      assertTrue(check(NEW, "_nvenc", EncoderCheck.testLimit()).contains(Encoder.NVENC_HEVC));
      assertFalse(check(NEW, "_nvenc", EncoderCheck.testLimit() + 1).contains(Encoder.NVENC_HEVC));
      assertFalse(check(NEW, "_nvenc", 0).contains(Encoder.NVENC_HEVC));
   }

   @Test void softwareIsAlwaysThere() {
      assertEquals(Arrays.asList(Encoder.X264), check(new String[0], "", 1));
      assertEquals(Arrays.asList(Encoder.X264), EncoderCheck.available("no such file"));
      assertEquals(Arrays.asList(Encoder.X264), EncoderCheck.available(""));
   }

   @Test void testsWithTheRealOptions() {
      for (Encoder e : Encoder.values()) {
         String c = String.join(" ", EncoderCheck.testCommand("ffmpeg", e));
         assertTrue(c.contains(String.join(" ", e.options(Encoder.DEFAULT_QUALITY, 1000, 30))), c);
      }
   }

   @Test void namesFromTheConfiguration() {
      for (Encoder e : Encoder.values())
         assertSame(e, Encoder.of(e.name()));
      assertSame(Encoder.X264, Encoder.of("something else"));
   }

   @Test void namesTheVersionAndItsYear() {
      assertEquals("8.1-full_build-www.gyan.dev (2026)", EncoderCheck.parseVersion("ffmpeg version 8.1-full_build-www.gyan.dev Copyright (c) 2000-2026 the FFmpeg developers"));
      assertEquals("N-79000-g66edd86 (2016)", EncoderCheck.parseVersion("ffmpeg version N-79000-g66edd86 Copyright (c) 2000-2016 the FFmpeg developers"));
      assertNull(EncoderCheck.version("no such file"));
   }
}
