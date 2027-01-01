package com.tivo.kmttg.push;

import static org.junit.jupiter.api.Assertions.*;

import java.io.File;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class VideoInfoTest {
   @TempDir Path dir;

   @Test void parsesKmttgEpisodeName() {
      VideoInfo v = VideoInfo.fromName("Best Medicine - s02e05 - Hare Today, Gone Tomorrow 2026-10-20.mkv");
      assertEquals("Best Medicine", v.title);
      assertEquals(2, v.season);
      assertEquals(5, v.episode);
      assertEquals("Hare Today, Gone Tomorrow", v.episodeTitle);
      assertEquals("2026-10-20", v.airDate);
      assertFalse(v.movie);
   }

   @Test void parsesYearSeasonsAndDatesInTheEpisodeTitle() {
      VideoInfo v = VideoInfo.fromName("CBS Evening News - s2026e237 - 11-02-2026 2026-11-02.mkv");
      assertEquals("CBS Evening News", v.title);
      assertEquals(2026, v.season);
      assertEquals(237, v.episode);
      assertEquals("11-02-2026", v.episodeTitle);
   }

   @Test void parsesNameWithoutEpisodeNumber() {
      VideoInfo v = VideoInfo.fromName("Father Brown -- Winds of Change 2023-04-01.mp4");
      assertEquals("Father Brown", v.title);
      assertEquals("Winds of Change", v.episodeTitle);
      assertFalse(v.hasEpisodeNumber());
      assertFalse(v.movie);
   }

   @Test void titleWithOnlyADateIsAShow() {
      VideoInfo v = VideoInfo.fromName("CBS News Chicago 600am - 2026-09-07.TiVo");
      assertEquals("CBS News Chicago 600am", v.title);
      assertEquals("2026-09-07", v.airDate);
      assertFalse(v.movie);
   }

   @Test void parsesMovieNames() {
      for (String name : new String[] {"Jurassic Park (1993).mkv", "Jurassic.Park.1993.1080p.WEB-DL.mkv", "Jurassic Park 1993.mp4"}) {
         VideoInfo v = VideoInfo.fromName(name);
         assertEquals("Jurassic Park", v.title, name);
         assertEquals(1993, v.year, name);
         assertTrue(v.movie, name);
      }
      VideoInfo v = VideoInfo.fromName("Wonder Woman 1984 (2020).mkv");
      assertEquals("Wonder Woman 1984", v.title);
      assertEquals(2020, v.year);
      v = VideoInfo.fromName("Blade.Runner.2049.2017.1080p.WEB-DL.mkv");
      assertEquals("Blade Runner 2049", v.title);
      assertEquals(2017, v.year);
      assertEquals("Freejack", VideoInfo.fromName("Freejack.mkv").title);
   }

   @Test void parsesSceneStyleEpisode() {
      VideoInfo v = VideoInfo.fromName("Father.Brown.S08E09.1080p.WEB.mkv");
      assertEquals("Father Brown", v.title);
      assertEquals(8, v.season);
      assertEquals(9, v.episode);
      assertEquals("", v.episodeTitle);
   }

   @Test void metadataFileGivesTheIdsAndTheRealTitle() throws Exception {
      File video = dir.resolve("Americas Test Kitchen - s23e29 - Episode 2204 2023-06-13.mp4").toFile();
      Files.writeString(new File(video.getPath() + ".txt").toPath(),
         "title : America's Test Kitchen\r\nseriesTitle : America's Test Kitchen\r\ndescription : a : b\r\n"
         + "isEpisode : true\r\nseriesId : SH0010327616\r\nprogramId : EP0010327616-0123456789\r\n");
      VideoInfo v = VideoInfo.forFile(video);
      assertEquals("America's Test Kitchen", v.title);
      assertEquals("a : b", v.description);
      assertTrue(v.hasIds());
      assertEquals(23, v.season);
   }

   @Test void findsMetadataLeftByAnEarlierStep() throws Exception {
      Path txt = Files.writeString(dir.resolve("Show - s01e02 - X 2024-01-31.TiVo.txt"), "title : Show\r\n");
      assertEquals(txt.toFile(), VideoInfo.findMetaFile(dir.resolve("Show - s01e02 - X 2024-01-31.mkv").toFile()));
      assertNull(VideoInfo.findMetaFile(dir.resolve("Other.mkv").toFile()));
   }

   @Test void idsMustBelongTogether() {
      assertTrue(VideoInfo.validIds("SH0265039095", "EP0265039095-0422721386"));
      assertTrue(VideoInfo.validIds("MV0000058192", "MV0000058192-0000058193"));
      assertFalse(VideoInfo.validIds("SH0265039095", "EP0265039096-0422721386"));
      assertFalse(VideoInfo.validIds("SH0265039095", "MV0265039095-0422721386"));
      assertFalse(VideoInfo.validIds("SH0265039095", ""));
      assertFalse(VideoInfo.validIds("EP01234567", "EP012345670001"));
   }

   @Test void writtenMetadataReadsBackAndIsNeverOverwritten() throws Exception {
      VideoInfo v = VideoInfo.fromName("Crime Scene Kitchen - s02e07 - The Merge 2023-07-24.mkv");
      v.title = "Crêpe Kitchen";
      v.seriesId = "SH0439924106";
      v.programId = "EP0439924106-0123456789";
      File video = dir.resolve("Crepe.mkv").toFile(), txt = new File(video.getPath() + ".txt");
      v.writeMeta(txt);
      VideoInfo r = VideoInfo.forFile(video);
      assertEquals("Crêpe Kitchen", r.title);
      assertEquals(v.programId, r.programId);
      assertEquals(2, r.season);
      assertEquals(7, r.episode);
      assertEquals("2023-07-24", r.airDate);
      assertFalse(r.movie);
      assertThrows(FileAlreadyExistsException.class, () -> v.writeMeta(txt));
   }

   @Test void theChosenEpisodeWinsOverTheFileName() throws Exception {
      File video = dir.resolve("Show - s10e04 - X.mkv").toFile();
      VideoInfo v = VideoInfo.forFile(video);
      v.episode = 105;
      v.writeMeta(new File(video.getPath() + ".txt"));
      VideoInfo r = VideoInfo.forFile(video);
      assertEquals(10, r.season);
      assertEquals(105, r.episode);
   }

   @Test void readsMetadataInTheOldWindowsCharacterSet() throws Exception {
      File video = dir.resolve("Crepe.mkv").toFile();
      Files.write(new File(video.getPath() + ".txt").toPath(), "title : Cr\u00eape\r\n".getBytes("windows-1252"));
      assertEquals("Cr\u00eape", VideoInfo.forFile(video).title);
   }

   @Test void aVeryLongNumberIsNotAnEpisode() {
      assertEquals("Cam s20241101123059e01", VideoInfo.fromName("Cam s20241101123059e01.mp4").title);
   }

   @Test void normalizeIgnoresPunctuationAndAccents() {
      assertEquals(VideoInfo.normalize("Cant Stop the Crepe"), VideoInfo.normalize("Can't Stop the Crêpe!"));
      assertEquals(VideoInfo.normalize("Superman and Lois"), VideoInfo.normalize("Superman & Lois"));
   }
}
