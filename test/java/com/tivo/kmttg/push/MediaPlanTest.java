package com.tivo.kmttg.push;

import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;

class MediaPlanTest {
   private static MediaPlan plan(String video, String... audio) {
      String[] lines = new String[audio.length + 2];
      lines[0] = "  Duration: 01:02:03.50, start: 0.000000, bitrate: 5000 kb/s";
      lines[1] = "  Stream #0:0[0x1](und): Video: " + video;
      for (int i=0; i<audio.length; ++i)
         lines[i + 2] = "  Stream #0:" + (i + 1) + "(eng): Audio: " + audio[i] + ", 48000 Hz, 5.1(side), fltp, 384 kb/s";
      return MediaPlan.parse(Arrays.asList(lines));
   }

   @Test void copiesWhatBothBoxesPlay() {
      MediaPlan p = plan("h264 (High), yuv420p(tv, bt709, progressive), 1920x1080 [SAR 1:1 DAR 16:9], 23.98 fps", "ac3", "aac (LC)");
      assertEquals(3723.5, p.duration);
      assertTrue(p.copiesVideo(Compatibility.MINI));
      assertTrue(p.copiesAudio(Compatibility.BOLT));
      assertTrue(plan("mpeg2video (Main) ([2][0][0][0] / 0x0002), yuv420p(tv, top first), 1920x1088, 29.97 fps").copiesVideo(Compatibility.MINI));
   }

   @Test void convertsWhatWouldBeBlackOrSilent() {
      assertFalse(plan("h264 (High 10), yuv420p10le(tv), 1920x1080, 24 fps").copiesVideo(Compatibility.BOLT));
      assertFalse(plan("h264 (High 4:2:2), yuv422p(tv), 1920x1080, 24 fps").copiesVideo(Compatibility.BOLT));
      assertFalse(plan("h264 (High), yuv420p(tv), 3840x2160, 30 fps").copiesVideo(Compatibility.BOLT));
      assertFalse(plan("av1 (Main), yuv420p(tv), 1920x1080, 24 fps").copiesVideo(Compatibility.BOLT));
      for (String a : new String[] {"eac3", "dts (DTS-HD MA)", "opus", "flac"})
         assertFalse(plan("h264 (High), yuv420p, 1280x720, 24 fps", "ac3", a).copiesAudio(Compatibility.BOLT), a);
   }

   @Test void hevcIsOnlyForTheTivoItself() {
      MediaPlan p = plan("hevc (Main 10) (HEVC / 0x43564548), yuv420p10le(tv, bt2020nc/bt2020/smpte2084), 3840x2160 [SAR 1:1 DAR 16:9], 24 fps");
      assertTrue(p.isHevc());
      assertFalse(p.copiesVideo(Compatibility.MINI));
      assertTrue(p.copiesVideo(Compatibility.BOLT));
   }

   @Test void hevcHasToBe420AsWell() {
      assertFalse(plan("hevc (Rext), yuv422p10le(tv), 1920x1080, 24 fps").copiesVideo(Compatibility.BOLT));
      assertFalse(plan("hevc (Rext), yuv420p12le(tv), 1920x1080, 24 fps").copiesVideo(Compatibility.BOLT));
      assertTrue(plan("hevc (Main), yuv420p(tv), 1920x1080, 24 fps").copiesVideo(Compatibility.BOLT));
   }

   @Test void convertsMoreThan60FramesPerSecond() {
      assertTrue(plan("h264 (High), yuv420p(progressive), 1280x720, 59.94 fps").copiesVideo(Compatibility.MINI));
      MediaPlan p = plan("h264 (High), yuv420p(progressive), 1280x720, 120 fps, 120 tbr");
      assertFalse(p.copiesVideo(Compatibility.BOLT));
      assertTrue(String.join(" ", p.command("ffmpeg", new File("in.mp4"), Compatibility.MINI, Encoder.X264, 20)).contains(",fps=60,scale="));
      p = plan("h264 (High), yuv420p(progressive), 1280x720, 119.88 fps");
      assertTrue(String.join(" ", p.command("ffmpeg", new File("in.mp4"), Compatibility.MINI, Encoder.X264, 20)).contains(",fps=60000/1001,scale="));
   }

   @Test void convertsVideoThatLiesOnItsSide() {
      String video = "  Stream #0:0[0x1](und): Video: h264 (High), yuv420p(progressive), 1920x1080, 30 fps";
      for (String line : new String[] {"      Display Matrix: rotation of 90.00 degrees", "      displaymatrix: rotation of -90.00 degrees"})
         assertFalse(MediaPlan.parse(Arrays.asList(video, "    Side data:", line)).copiesVideo(Compatibility.BOLT), line);
      assertTrue(MediaPlan.parse(Arrays.asList(video, "      Display Matrix: rotation of -0.00 degrees")).copiesVideo(Compatibility.BOLT));
      assertTrue(MediaPlan.parse(Arrays.asList(video, "  Stream #0:1: Video: mjpeg, yuvj420p, 160x120", "      Display Matrix: rotation of 90.00 degrees")).copiesVideo(Compatibility.BOLT));
   }

   @Test void convertsWhatIsTooFastForAMini() {
      String video = "  Stream #0:0: Video: h264 (High), yuv420p(tv), 1920x1080, 24 fps";
      MediaPlan p = MediaPlan.parse(Arrays.asList("  Duration: 02:00:00.00, start: 0.000000, bitrate: 30000 kb/s", video));
      assertTrue(p.copiesVideo(Compatibility.MINI));
      p = MediaPlan.parse(Arrays.asList("  Duration: 02:00:00.00, start: 0.000000, bitrate: 30001 kb/s", video));
      assertFalse(p.copiesVideo(Compatibility.MINI));
      assertTrue(p.copiesVideo(Compatibility.BOLT));
      assertTrue(p.sizeLimit(Compatibility.MINI, Encoder.X264, 20) > 0);
      for (int rate : new int[] {61700, 63000}) {
         MediaPlan fast = MediaPlan.parse(Arrays.asList("  Duration: 00:01:06.00, start: 0.000000, bitrate: " + rate + " kb/s", video));
         assertEquals(rate == 61700, fast.copiesVideo(Compatibility.BOLT), "the fastest that was played had 61700");
      }
      assertEquals(0, p.sizeLimit(Compatibility.BOLT, Encoder.X264, 20));
      assertTrue(String.join(" ", p.command("ffmpeg", new File("in.mkv"), Compatibility.MINI, Encoder.X264, 20)).contains("-c:v libx264"));
   }

   @Test void theMiniLimitIsTheSameForMpeg2() {
      String video = "  Stream #0:0: Video: mpeg2video (Main), yuv420p(tv, top first), 1920x1080, 29.97 fps";
      for (int rate : new int[] {30000, 30001}) {
         MediaPlan p = MediaPlan.parse(Arrays.asList("  Duration: 01:00:00.00, start: 0.000000, bitrate: " + rate + " kb/s", video));
         assertEquals(rate == 30000 ? null : "it has more than 30 Mbit/s", p.whyConverted(Compatibility.MINI));
         assertTrue(p.copiesVideo(Compatibility.BOLT));
      }
   }

   @Test void takesTheFilmNotTheCoverAndConvertsOnlyTheBadAudio() {
      MediaPlan p = MediaPlan.parse(Arrays.asList(
         "  Stream #0:0: Video: mjpeg (Baseline), yuvj420p(pc), 600x900 [SAR 1:1 DAR 2:3], 90k tbr (attached pic)",
         "  Stream #0:1: Video: h264 (High), yuv420p, 1280x720, 25 fps",
         "  Stream #0:2: Audio: eac3, 48000 Hz", "  Stream #0:3: Audio: ac3, 48000 Hz", "  Stream #0:4: Subtitle: subrip"));
      List<String> c = p.command("ffmpeg", new File("in.mkv"), Compatibility.MINI, Encoder.X264, 20);
      String s = String.join(" ", c);
      assertTrue(s.contains("-map 0:1 -map 0:2 -map 0:3 -c:v copy -r 20 -c:a:0 ac3 -b:a:0 448k -ar:a:0 48000 -c:a:1 copy -f mpegts pipe:1"), s);
   }

   @Test void onlyConvertedVideoHasALimit() {
      assertEquals(0, plan("h264 (High), yuv420p, 1920x1080, 24 fps", "eac3").sizeLimit(Compatibility.MINI, Encoder.X264, 20));
      MediaPlan p = plan("hevc (Main), yuv420p(tv), 1920x1080, 24 fps", "eac3");
      assertEquals(0, p.sizeLimit(Compatibility.BOLT, Encoder.X264, 20));
      double mbit = p.sizeLimit(Compatibility.MINI, Encoder.X264, 20) * 8 / 1e6 / p.duration;
      assertTrue(mbit > 8.8 && mbit < 9.6, "" + mbit);
   }

   @Test void hevcIsOnlyMadeIfItCanBeWatched() {
      MediaPlan p = plan("av1 (Main), yuv420p10le(tv), 3840x2160, 24 fps", "opus");
      String s = String.join(" ", p.command("ffmpeg", new File("in.mkv"), Compatibility.MINI, Encoder.AMF_HEVC, 20));
      assertTrue(s.contains("-c:v h264_amf"), s);
      assertTrue(s.contains("1920/iw"), s);
      s = String.join(" ", p.command("ffmpeg", new File("in.mkv"), Compatibility.BOLT, Encoder.AMF_HEVC, 20));
      assertTrue(s.contains("-c:v hevc_amf"), s);
      assertTrue(s.contains("3840/iw"), s);
      for (Encoder e : Encoder.values()) {
         assertFalse(MediaPlan.encoder(Compatibility.MINI, e).hevc);
         assertSame(e, MediaPlan.encoder(Compatibility.BOLT, e));
         assertFalse(e.software().hevc != e.hevc);
      }
      assertSame(Encoder.NVENC_H264, Encoder.NVENC_HEVC.h264());
      assertSame(Encoder.QSV_H264, Encoder.QSV_HEVC.h264());
   }

   @Test void betterQualityGetsMoreRoomAndHevcLess() {
      MediaPlan p = plan("av1 (Main), yuv420p(tv), 1920x1080, 24 fps");
      assertEquals(8000, p.videoRate(Compatibility.MINI, Encoder.X264, 20));
      assertEquals(16000, p.videoRate(Compatibility.MINI, Encoder.X264, 14));
      assertEquals(4000, p.videoRate(Compatibility.MINI, Encoder.X264, 26));
      assertEquals(6000, p.videoRate(Compatibility.BOLT, Encoder.X265, 20));
      assertEquals(8000, p.videoRate(Compatibility.MINI, Encoder.X265, 20), "becomes H.264");
      // A fallback to software has to fit in what the TiVo was told
      for (Encoder e : Encoder.values())
         assertEquals(p.sizeLimit(Compatibility.BOLT, e.software(), 17), p.sizeLimit(Compatibility.BOLT, e, 17));
   }

   @Test void everyEncoderHasQualityLimitAndKeyframes() {
      String[] expected = {
         "-c:v libx264 -preset veryfast -crf 18 -force_key_frames expr:gte(t,n_forced*2) -maxrate 8000k -bufsize 16000k -pix_fmt yuv420p -a53cc 1",
         "-c:v h264_nvenc -profile:v high -preset slow -rc vbr -cq 18 -b:v 0 -g 48 -maxrate 7200k -bufsize 14400k -pix_fmt nv12",
         "-c:v h264_qsv -preset veryslow -look_ahead 0 -global_quality:v 18 -b:v 6400k -g 48 -maxrate 7200k -bufsize 14400k -pix_fmt nv12",
         "-c:v h264_amf -profile:v high -quality balanced -rc vbr_peak -qmin 18 -frame_skipping 1 -b:v 7200k -g 48 -maxrate 8000k -bufsize 16000k -pix_fmt nv12 -bsf:v h264_metadata=zero_new_constraint_set_flags=1",
         "-c:v libx265 -preset veryfast -crf 18 -x265-params keyint=48:open-gop=0:vbv-maxrate=8000:vbv-bufsize=16000:log-level=error -maxrate 8000k -bufsize 16000k -pix_fmt yuv420p -a53cc 1",
         "-c:v hevc_nvenc -preset slow -rc vbr -cq 18 -b:v 0 -g 48 -maxrate 7200k -bufsize 14400k -pix_fmt nv12",
         "-c:v hevc_qsv -preset veryslow -global_quality:v 18 -b:v 6400k -g 48 -idr_interval 1 -maxrate 7200k -bufsize 14400k -pix_fmt nv12",
         "-c:v hevc_amf -quality balanced -rc vbr_peak -min_qp_i 18 -min_qp_p 18 -skip_frame 1 -b:v 7200k -g 48 -maxrate 8000k -bufsize 16000k -pix_fmt nv12"};
      for (Encoder e : Encoder.values())
         assertEquals(expected[e.ordinal()], String.join(" ", e.options(18, 8000, 23.98)));
      assertTrue(Encoder.X265.options(18, 8000, 0).contains("keyint=48:open-gop=0:vbv-maxrate=8000:vbv-bufsize=16000:log-level=error"));
   }

   @Test void theDurationComesFromThePackets() {
      // An unfinished mkv, for which ffprobe gave 38792 s
      MediaPlan p = MediaPlan.parse(Arrays.asList("  Duration: 10:46:32.00, start: 0.000000, bitrate: 384 kb/s",
         "  Stream #0:0: Video: av1 (Main), yuv420p(tv), 1920x1080, 24 fps", "  Stream #0:1: Audio: ac3, 48000 Hz, 5.1, fltp, 384 kb/s"));
      long wrong = p.sizeLimit(Compatibility.MINI, Encoder.X264, 20);
      double end = 0;
      for (String line : new String[] {"#software: Lavf", "#tb 0: 1/1000", "#tb 1: 1/90000", "#sample_rate 1: 48000",
            "0,          0,          0,       42,    13841, 0x6f47f3f5",
            "0,    2699958,    2700000,       42,    13841, 0x6f47f3f5, F=0x0",
            "1,  242000000,  242000000,     2880,     1536, 0xb420cf48, S=1, MPEGTS Stream ID,        1, 0x00bd00bd",
            "0, -9223372036854775808, -9223372036854775808, 0, 10, 0x00000001", "garbage", ""})
         end = Math.max(end, p.addPacket(line));
      assertEquals(2700.042, end, 0.001);
      p.setDuration(end, 2700L * 6000 * 125);
      assertEquals(8000, p.videoRate(Compatibility.MINI, Encoder.X264, 20));
      assertTrue(p.sizeLimit(Compatibility.MINI, Encoder.X264, 20) < wrong);
      assertEquals(9.35, p.sizeLimit(Compatibility.MINI, Encoder.X264, 20) * 8 / 1e6 / end, 0.05);
   }

   @Test void aFileWithoutADurationIsStillMeasured() {
      MediaPlan p = MediaPlan.parse(Arrays.asList("  Duration: N/A, start: 0.000000, bitrate: N/A",
         "  Stream #0:0: Video: hevc (Main), yuv420p(tv), 1920x1080, 24 fps"));
      assertEquals(0, p.duration);
      String s = String.join(" ", p.packetCommand("ffmpeg", new File("in.mkv")));
      assertTrue(s.endsWith("-map 0:0 -c copy -f framecrc pipe:1"), s);
      p.setDuration(100, 100 * 1000 * 125);
      assertEquals(2500, p.videoRate(Compatibility.MINI, Encoder.X264, 20), "2.5 times the original");
   }

   @Test void hevcLargerThan4kIsConverted() {
      for (String size : new String[] {"4000x2160", "4096x2160", "3840x2400"})
         assertFalse(plan("hevc (Main 10), yuv420p10le(tv), " + size + ", 24 fps").copiesVideo(Compatibility.BOLT), size);
      assertTrue(plan("hevc (Main 10), yuv420p10le(tv), 3840x2160, 59.94 fps").copiesVideo(Compatibility.BOLT));
   }

   @Test void aBoltPlaysTallerH264() {
      MediaPlan p = plan("h264 (High), yuv420p(tv), 1920x1200, 24 fps");
      assertTrue(p.copiesVideo(Compatibility.BOLT));
      assertEquals("it is larger than 1920x1088", p.whyConverted(Compatibility.MINI));
      assertFalse(plan("h264 (High), yuv420p(tv), 1936x1080, 24 fps").copiesVideo(Compatibility.BOLT));
   }

   private static String why(String sps, Compatibility target) throws Exception {
      MediaPlan p = plan("h264 (High), yuv420p(tv), 1920x1080, 24 fps");
      byte[] b = new byte[sps.length() / 2];
      for (int i = 0; i < b.length; ++i)
         b[i] = (byte)Integer.parseInt(sps.substring(2 * i, 2 * i + 2), 16);
      assertTrue(p.readHeader(new ByteArrayInputStream(b)));
      return p.whyConverted(target);
   }

   // Headers of the clips that were played on a Bolt and a Mini, after an access unit delimiter
   @Test void looksAtTheH264Header() throws Exception {
      String start = "0000000109f0000001", end = "00000168";
      String refs16 = start + "67640033ac720440780227e5c04400000fa40002ee003c60c61180" + end;
      assertNull(why(refs16, Compatibility.BOLT));
      assertEquals("it has 16 reference frames", why(refs16, Compatibility.MINI));
      String interlaced = start + "67640028acd94078044fde022000007d20001d4c03e2c5b2c0" + end;
      assertNull(why(interlaced, Compatibility.MINI), "4 reference frames");
      for (Compatibility c : Compatibility.values()) {
         if (c == Compatibility.EVERYTHING)
            continue;
         assertEquals("it is H.264 level 5.2", why(start + "67640034acc8501e0089f9701100000303e90000bb800f183196" + end, c));
         assertEquals("it is H.264 with constraint_set5_flag", why(start + "67640428acb403c0113f2e022000007d2000177001e30654", c));
      }
   }

   @Test void withoutAHeaderTheRestStillCounts() throws Exception {
      MediaPlan p = plan("h264 (High), yuv420p(tv), 1920x1080, 24 fps");
      assertFalse(p.readHeader(new ByteArrayInputStream(new byte[] {0, 0, 1, 0x67, 100, 0, 40})), "cut off");
      assertFalse(p.readHeader(new ByteArrayInputStream(new byte[100])));
      assertTrue(p.copiesVideo(Compatibility.MINI));
   }

   @Test void readsPastScalingLists() throws Exception {
      // profile 100, level 4.0, id 0, 4:2:0, 8 bits, a matrix with one list of 16 (all 8) and one that ends at once, then 16 frames of 120x68
      StringBuilder bits = new StringBuilder("01100100" + "00000000" + "00101000" + "1" + "010" + "1" + "1" + "0" + "1");
      bits.append("1").append("1111111111111111").append("1").append("000010001").append("000000");
      bits.append("1" + "011" + "000010001" + "0" + "0000001111000" + "0000001000100" + "1" + "1");
      while (bits.length() % 8 != 0)
         bits.append('0');
      StringBuilder hex = new StringBuilder("00000167");
      for (int i = 0; i < bits.length(); i += 8)
         hex.append(String.format("%02x", Integer.parseInt(bits.substring(i, i + 8), 2)));
      assertEquals("it has 16 reference frames", why(hex.toString(), Compatibility.MINI));
   }

   @Test void aRoamioIsLikeAMini() {
      for (String v : new String[] {"h264 (High), yuv420p, 1920x1080, 59.94 fps", "h264 (High), yuv420p, 1920x1200, 24 fps",
            "hevc (Main), yuv420p(tv), 1920x1080, 24 fps", "mpeg2video (Main), yuv420p(tv), 1920x1080, 59.94 fps"})
         assertEquals(plan(v).whyConverted(Compatibility.MINI), plan(v).whyConverted(Compatibility.ROAMIO), v);
   }

   @Test void aPremiereGets1080pWith30FramesAtMost() {
      for (String v : new String[] {"1280x720, 59.94 fps", "1280x720, 60 fps", "1920x1080, 29.97 fps", "1920x1080, 30 fps", "1920x1088, 23.98 fps"})
         assertNull(plan("h264 (High), yuv420p, " + v).whyConverted(Compatibility.PREMIERE), v);
      assertEquals("it has more than 30 frames per second at this size", plan("h264 (High), yuv420p, 1920x1080, 59.94 fps").whyConverted(Compatibility.PREMIERE));
      assertEquals("it is HEVC (H.265)", plan("hevc (Main), yuv420p(tv), 3840x2160, 23.98 fps").whyConverted(Compatibility.PREMIERE), "the real reason first");
      // What is made must not be too fast again
      String[][] made = {{"h264 (High), yuv420p, 1920x1080, 59.94 fps", "fps=30000/1001,"}, {"h264 (High), yuv420p, 1920x1080, 60 fps", "fps=30,"},
         {"h264 (High), yuv420p, 1920x1080, 50 fps", "fps=25,"}, {"hevc (Main), yuv420p(tv), 3840x2160, 119.88 fps", "fps=30000/1001,"},
         {"h264 (High), yuv420p, 1280x720, 120 fps", "fps=60,"}, {"hevc (Main), yuv420p(tv), 1280x720, 59.94 fps", null}, {"hevc (Main), yuv420p(tv), 3840x2160, 23.98 fps", null}};
      for (String[] m : made) {
         MediaPlan p = plan(m[0]);
         String s = String.join(" ", p.command("ffmpeg", new File("in.mkv"), Compatibility.PREMIERE, Encoder.X264, 20));
         assertEquals(m[1] != null, s.contains("fps="), s);
         assertTrue(m[1] == null || s.contains(m[1]), s);
      }
      assertEquals(30, plan(made[1][0]).newFps(Compatibility.PREMIERE, Encoder.X264));
      assertEquals(8000, plan(made[0][0]).videoRate(Compatibility.PREMIERE, Encoder.X264, 20), "no more for 60 frames");
      assertEquals(16000, plan(made[0][0]).videoRate(Compatibility.PREMIERE, Encoder.X264, 14));
      assertEquals(18000, plan("hevc (Main), yuv420p(tv), 1280x720, 59.94 fps").videoRate(Compatibility.PREMIERE, Encoder.X264, 2), "within its limit");
   }

   @Test void unknownProfilesAreTheSafeOne() {
      assertSame(Compatibility.BOLT, Compatibility.of("BOLT"));
      assertSame(Compatibility.MINI, Compatibility.of("a later version's"));
   }

   @Test void forTestingEverythingIsCopied() throws Exception {
      MediaPlan p = plan("hevc (Rext), yuv422p12le(tv), 8192x4320, 120 fps", "eac3", "dts (DTS)", "flac");
      assertTrue(p.copiesVideo(Compatibility.EVERYTHING));
      assertEquals(0, p.sizeLimit(Compatibility.EVERYTHING, Encoder.X264, 20));
      String s = String.join(" ", p.command("ffmpeg", new File("in.mkv"), Compatibility.EVERYTHING, Encoder.X264, 20));
      assertTrue(s.contains("-c:v copy -r 20 -c:a:0 copy -c:a:1 copy -c:a:2 ac3"), s);
      assertNull(why("0000000167640034acc8501e0089f9701100000303e90000bb800f18319600000168", Compatibility.EVERYTHING));
      assertEquals("a copy cannot hold vp9", plan("vp9 (Profile 0), yuv420p(tv), 1920x1080, 24 fps").whyConverted(Compatibility.EVERYTHING));
   }

   @Test void losslessSoundThatIsCopiedFitsInTheLimit() {
      MediaPlan p = MediaPlan.parse(Arrays.asList("  Duration: 01:00:00.00, start: 0.000000, bitrate: 12000 kb/s",
         "  Stream #0:0: Video: av1 (Main), yuv420p(tv), 1920x1080, 24 fps", "  Stream #0:1: Audio: dts (DTS-HD MA), 48000 Hz, 7.1, s32p (24 bit)"));
      double video = p.videoRate(Compatibility.EVERYTHING, Encoder.X264, 20) * 1.1;
      assertTrue(p.sizeLimit(Compatibility.EVERYTHING, Encoder.X264, 20) / 125.0 / 3600 > video + 12000);
      assertTrue(p.sizeLimit(Compatibility.BOLT, Encoder.X264, 20) / 125.0 / 3600 < video + 1000, "AC-3 there");
   }

   @Test void aCopyGetsAClockOftenEnough() {
      MediaPlan p = plan("h264 (High), yuv420p(progressive), 1920x1080, 23.98 fps");
      assertTrue(String.join(" ", p.command("ffmpeg", new File("in.mkv"), Compatibility.BOLT, Encoder.X264, 20)).contains(" -c:v copy -r 20 "));
      p = plan("av1 (Main), yuv420p(tv), 1920x1080, 24 fps");
      // There it would drop pictures
      assertFalse(p.command("ffmpeg", new File("in.mkv"), Compatibility.BOLT, Encoder.X264, 20).contains("-r"));
   }

   @Test void noVideo() {
      assertFalse(MediaPlan.parse(Arrays.asList("in.txt: Invalid data found when processing input")).hasVideo());
   }
}
