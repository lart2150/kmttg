package com.tivo.kmttg.push;

import static org.junit.jupiter.api.Assertions.*;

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
      assertTrue(p.copiesVideo(false));
      assertTrue(p.copiesAudio());
      assertTrue(plan("mpeg2video (Main) ([2][0][0][0] / 0x0002), yuv420p(tv, top first), 1920x1088, 29.97 fps").copiesVideo(false));
   }

   @Test void convertsWhatWouldBeBlackOrSilent() {
      assertFalse(plan("h264 (High 10), yuv420p10le(tv), 1920x1080, 24 fps").copiesVideo(true));
      assertFalse(plan("h264 (High 4:2:2), yuv422p(tv), 1920x1080, 24 fps").copiesVideo(true));
      assertFalse(plan("h264 (High), yuv420p(tv), 3840x2160, 30 fps").copiesVideo(true));
      assertFalse(plan("av1 (Main), yuv420p(tv), 1920x1080, 24 fps").copiesVideo(true));
      for (String a : new String[] {"eac3", "dts (DTS-HD MA)", "opus", "flac"})
         assertFalse(plan("h264 (High), yuv420p, 1280x720, 24 fps", "ac3", a).copiesAudio(), a);
   }

   @Test void hevcIsOnlyForTheTivoItself() {
      MediaPlan p = plan("hevc (Main 10) (HEVC / 0x43564548), yuv420p10le(tv, bt2020nc/bt2020/smpte2084), 3840x2160 [SAR 1:1 DAR 16:9], 24 fps");
      assertTrue(p.isHevc());
      assertFalse(p.copiesVideo(false));
      assertTrue(p.copiesVideo(true));
   }

   @Test void hevcHasToBe420AsWell() {
      assertFalse(plan("hevc (Rext), yuv422p10le(tv), 1920x1080, 24 fps").copiesVideo(true));
      assertFalse(plan("hevc (Rext), yuv420p12le(tv), 1920x1080, 24 fps").copiesVideo(true));
      assertTrue(plan("hevc (Main), yuv420p(tv), 1920x1080, 24 fps").copiesVideo(true));
   }

   @Test void convertsMoreThan60FramesPerSecond() {
      assertTrue(plan("h264 (High), yuv420p(progressive), 1280x720, 59.94 fps").copiesVideo(false));
      MediaPlan p = plan("h264 (High), yuv420p(progressive), 1280x720, 120 fps, 120 tbr");
      assertFalse(p.copiesVideo(true));
      assertTrue(String.join(" ", p.command("ffmpeg", new File("in.mp4"), false, Encoder.X264, 20)).contains(",fps=60,scale="));
      p = plan("h264 (High), yuv420p(progressive), 1280x720, 119.88 fps");
      assertTrue(String.join(" ", p.command("ffmpeg", new File("in.mp4"), false, Encoder.X264, 20)).contains(",fps=60000/1001,scale="));
   }

   @Test void convertsVideoThatLiesOnItsSide() {
      String video = "  Stream #0:0[0x1](und): Video: h264 (High), yuv420p(progressive), 1920x1080, 30 fps";
      for (String line : new String[] {"      Display Matrix: rotation of 90.00 degrees", "      displaymatrix: rotation of -90.00 degrees"})
         assertFalse(MediaPlan.parse(Arrays.asList(video, "    Side data:", line)).copiesVideo(true), line);
      assertTrue(MediaPlan.parse(Arrays.asList(video, "      Display Matrix: rotation of -0.00 degrees")).copiesVideo(true));
      assertTrue(MediaPlan.parse(Arrays.asList(video, "  Stream #0:1: Video: mjpeg, yuvj420p, 160x120", "      Display Matrix: rotation of 90.00 degrees")).copiesVideo(true));
   }

   @Test void convertsWhatIsTooFastForAMini() {
      String video = "  Stream #0:0: Video: h264 (High), yuv420p(tv), 1920x1080, 24 fps";
      MediaPlan p = MediaPlan.parse(Arrays.asList("  Duration: 02:00:00.00, start: 0.000000, bitrate: 30000 kb/s", video));
      assertTrue(p.copiesVideo(false));
      p = MediaPlan.parse(Arrays.asList("  Duration: 02:00:00.00, start: 0.000000, bitrate: 30001 kb/s", video));
      assertFalse(p.copiesVideo(false));
      assertTrue(p.copiesVideo(true));
      assertTrue(p.sizeLimit(false, Encoder.X264, 20) > 0);
      assertEquals(0, p.sizeLimit(true, Encoder.X264, 20));
      assertTrue(String.join(" ", p.command("ffmpeg", new File("in.mkv"), false, Encoder.X264, 20)).contains("-c:v libx264"));
   }

   @Test void takesTheFilmNotTheCoverAndConvertsOnlyTheBadAudio() {
      MediaPlan p = MediaPlan.parse(Arrays.asList(
         "  Stream #0:0: Video: mjpeg (Baseline), yuvj420p(pc), 600x900 [SAR 1:1 DAR 2:3], 90k tbr (attached pic)",
         "  Stream #0:1: Video: h264 (High), yuv420p, 1280x720, 25 fps",
         "  Stream #0:2: Audio: eac3, 48000 Hz", "  Stream #0:3: Audio: ac3, 48000 Hz", "  Stream #0:4: Subtitle: subrip"));
      List<String> c = p.command("ffmpeg", new File("in.mkv"), false, Encoder.X264, 20);
      String s = String.join(" ", c);
      assertTrue(s.contains("-map 0:1 -map 0:2 -map 0:3 -c:v copy -r 20 -c:a:0 ac3 -b:a:0 448k -ar:a:0 48000 -c:a:1 copy -f mpegts pipe:1"), s);
   }

   @Test void onlyConvertedVideoHasALimit() {
      assertEquals(0, plan("h264 (High), yuv420p, 1920x1080, 24 fps", "eac3").sizeLimit(false, Encoder.X264, 20));
      MediaPlan p = plan("hevc (Main), yuv420p(tv), 1920x1080, 24 fps", "eac3");
      assertEquals(0, p.sizeLimit(true, Encoder.X264, 20));
      double mbit = p.sizeLimit(false, Encoder.X264, 20) * 8 / 1e6 / p.duration;
      assertTrue(mbit > 8.8 && mbit < 9.6, "" + mbit);
   }

   @Test void hevcIsOnlyMadeIfItCanBeWatched() {
      MediaPlan p = plan("av1 (Main), yuv420p10le(tv), 3840x2160, 24 fps", "opus");
      String s = String.join(" ", p.command("ffmpeg", new File("in.mkv"), false, Encoder.AMF_HEVC, 20));
      assertTrue(s.contains("-c:v h264_amf"), s);
      assertTrue(s.contains("1920/iw"), s);
      s = String.join(" ", p.command("ffmpeg", new File("in.mkv"), true, Encoder.AMF_HEVC, 20));
      assertTrue(s.contains("-c:v hevc_amf"), s);
      assertTrue(s.contains("3840/iw"), s);
      for (Encoder e : Encoder.values()) {
         assertFalse(MediaPlan.encoder(false, e).hevc);
         assertSame(e, MediaPlan.encoder(true, e));
         assertFalse(e.software().hevc != e.hevc);
      }
      assertSame(Encoder.NVENC_H264, Encoder.NVENC_HEVC.h264());
      assertSame(Encoder.QSV_H264, Encoder.QSV_HEVC.h264());
   }

   @Test void betterQualityGetsMoreRoomAndHevcLess() {
      MediaPlan p = plan("av1 (Main), yuv420p(tv), 1920x1080, 24 fps");
      assertEquals(8000, p.videoRate(false, Encoder.X264, 20));
      assertEquals(16000, p.videoRate(false, Encoder.X264, 14));
      assertEquals(4000, p.videoRate(false, Encoder.X264, 26));
      assertEquals(6000, p.videoRate(true, Encoder.X265, 20));
      assertEquals(8000, p.videoRate(false, Encoder.X265, 20), "becomes H.264");
      // A fallback to software has to fit in what the TiVo was told
      for (Encoder e : Encoder.values())
         assertEquals(p.sizeLimit(true, e.software(), 17), p.sizeLimit(true, e, 17));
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
      long wrong = p.sizeLimit(false, Encoder.X264, 20);
      double end = 0;
      for (String line : new String[] {"#software: Lavf", "#tb 0: 1/1000", "#tb 1: 1/90000", "#sample_rate 1: 48000",
            "0,          0,          0,       42,    13841, 0x6f47f3f5",
            "0,    2699958,    2700000,       42,    13841, 0x6f47f3f5, F=0x0",
            "1,  242000000,  242000000,     2880,     1536, 0xb420cf48, S=1, MPEGTS Stream ID,        1, 0x00bd00bd",
            "0, -9223372036854775808, -9223372036854775808, 0, 10, 0x00000001", "garbage", ""})
         end = Math.max(end, p.addPacket(line));
      assertEquals(2700.042, end, 0.001);
      p.setDuration(end, 2700L * 6000 * 125);
      assertEquals(8000, p.videoRate(false, Encoder.X264, 20));
      assertTrue(p.sizeLimit(false, Encoder.X264, 20) < wrong);
      assertEquals(9.35, p.sizeLimit(false, Encoder.X264, 20) * 8 / 1e6 / end, 0.05);
   }

   @Test void aFileWithoutADurationIsStillMeasured() {
      MediaPlan p = MediaPlan.parse(Arrays.asList("  Duration: N/A, start: 0.000000, bitrate: N/A",
         "  Stream #0:0: Video: hevc (Main), yuv420p(tv), 1920x1080, 24 fps"));
      assertEquals(0, p.duration);
      String s = String.join(" ", p.packetCommand("ffmpeg", new File("in.mkv")));
      assertTrue(s.endsWith("-map 0:0 -c copy -f framecrc pipe:1"), s);
      p.setDuration(100, 100 * 1000 * 125);
      assertEquals(2500, p.videoRate(false, Encoder.X264, 20), "2.5 times the original");
   }

   @Test void aCopyGetsAClockOftenEnough() {
      MediaPlan p = plan("h264 (High), yuv420p(progressive), 1920x1080, 23.98 fps");
      assertTrue(String.join(" ", p.command("ffmpeg", new File("in.mkv"), true, Encoder.X264, 20)).contains(" -c:v copy -r 20 "));
      p = plan("av1 (Main), yuv420p(tv), 1920x1080, 24 fps");
      // There it would drop pictures
      assertFalse(p.command("ffmpeg", new File("in.mkv"), true, Encoder.X264, 20).contains("-r"));
   }

   @Test void noVideo() {
      assertFalse(MediaPlan.parse(Arrays.asList("in.txt: Invalid data found when processing input")).hasVideo());
   }
}
