/*
 * Copyright 2026-Present Brian Engert <lart2150@gmail.com>.
 *
 * This file is part of kmttg package.
 *
 * kmttg is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This software is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this project.  If not, see <http://www.gnu.org/licenses/>.
 */
package com.tivo.kmttg.gui.dialog;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import javax.swing.DefaultComboBoxModel;
import javax.swing.DefaultListCellRenderer;
import javax.swing.DefaultListModel;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JDialog;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSpinner;
import javax.swing.JTextField;
import javax.swing.ListSelectionModel;
import javax.swing.SpinnerNumberModel;

import net.miginfocom.swing.MigLayout;

import com.tivo.kmttg.gui.swing.SwingUtil;
import com.tivo.kmttg.main.config;
import com.tivo.kmttg.main.jobData;
import com.tivo.kmttg.main.jobMonitor;
import com.tivo.kmttg.push.Compatibility;
import com.tivo.kmttg.push.Encoder;
import com.tivo.kmttg.push.EncoderCheck;
import com.tivo.kmttg.push.IdSearch;
import com.tivo.kmttg.push.MakCheck;
import com.tivo.kmttg.push.PushItem;
import com.tivo.kmttg.push.VideoInfo;
import com.tivo.kmttg.rpc.Remote;
import com.tivo.kmttg.util.log;

/**
 * Asks which TiVo a video file goes to and which show it is, so that it ends
 * up with its real TiVo ids. Takes them from the metadata file if there is
 * one, otherwise searches by file name and lets the user correct the result.
 */
public class pushToTivo {
   /** A blocking question to a TiVo. */
   private interface Query<T> {
      T ask(IdSearch search) throws Exception;
   }

   private interface Answer<T> {
      void show(T result);
   }

   // The first entry of the program list when the metadata file has the ids, and the last one always
   private static final String MADE_UP = "None of these: copy it without real TiVo ids";

   private final File video;
   private final VideoInfo info;
   private final boolean isTivo;
   private final String fromFile;
   private volatile int query = 0;   // a newer query makes the answer to an older one useless

   private JDialog dialog = null;
   private JComboBox<String> tivo = null;
   private JTextField title = null, season = null;
   private JComboBox<IdSearch.Title> titles = null;
   private DefaultListModel<Object> programs = null;
   private JList<Object> list = null;
   private JLabel status = null;
   private JCheckBox save = null;
   private JComboBox<Compatibility> compatibility = null;
   private JComboBox<Encoder> encoder = null;
   private JSpinner quality = null;
   private Encoder wanted = config.push_encoder;   // the last choice, also when it is not in the list now
   private List<Encoder> encoders = null;          // the ones that work, null until that is known
   private final JLabel captions = new JLabel(" "), warning = new JLabel(" ");
   private JButton push = null;
   private boolean filling = false;

   /** Ask about each file in turn. */
   public static void show(JFrame frame, List<File> files) {
      List<String> tivos = new ArrayList<String>();
      for (String name : config.getTivoNames()) {
         if (config.rpcEnabled(name))
            tivos.add(name);
      }
      if (tivos.isEmpty()) {
         SwingUtil.error(frame, "Push to TiVo", "This needs a series 4 or later TiVo with RPC enabled in the kmttg configuration.");
         return;
      }
      for (File f : files) {
         pushToTivo d = new pushToTivo(f, tivos);
         d.create(frame);
         d.lookup();
         d.checkEncoders();
         d.dialog.setVisible(true);
         d.dialog.dispose();
      }
   }

   pushToTivo(File video, List<String> tivos) {
      this.video = video;
      info = VideoInfo.forFile(video);
      isTivo = PushItem.isTivoFile(video);
      fromFile = info.hasIds() && ! isTivo ? describe(info) + "   [from " + info.metaFile.getName() + "]" : null;
      tivo = new JComboBox<String>(tivos.toArray(new String[0]));
   }

   JDialog create(JFrame frame) {
      dialog = new JDialog(frame, "Push to TiVo", true);
      SwingUtil.loadIcons(dialog);
      dialog.setDefaultCloseOperation(JDialog.HIDE_ON_CLOSE);
      dialog.addWindowListener(new WindowAdapter() {
         @Override public void windowClosing(WindowEvent e) {
            query++;
         }
      });

      JPanel p = new JPanel(new MigLayout("insets 8, fillx, wrap 2", "[][grow, fill]"));
      p.add(new JLabel("File"));
      p.add(new JLabel(video.getName()), "wmin 0");
      p.add(new JLabel("Copy to"));
      p.add(tivo, "growx 0");
      tivo.addActionListener(e -> lookup());

      title = new JTextField(info.title);
      season = new JTextField(info.season >= 0 ? "" + info.season : "", 5);
      titles = new JComboBox<IdSearch.Title>();
      titles.setRenderer(new DefaultListCellRenderer() {
         private static final long serialVersionUID = 1L;
         @Override public Component getListCellRendererComponent(JList<?> l, Object v, int i, boolean s, boolean f) {
            return super.getListCellRendererComponent(l, v == null ? "" : describe((IdSearch.Title)v), i, s, f);
         }
      });
      // A long description must not set the width of the dialog
      titles.setPrototypeDisplayValue(new IdSearch.Title());
      programs = new DefaultListModel<Object>();
      list = new JList<Object>(programs);
      list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
      list.setVisibleRowCount(10);
      list.setCellRenderer(new DefaultListCellRenderer() {
         private static final long serialVersionUID = 1L;
         @Override public Component getListCellRendererComponent(JList<?> l, Object v, int i, boolean s, boolean f) {
            return super.getListCellRendererComponent(l, v instanceof IdSearch.Program ? line((IdSearch.Program)v) : v, i, s, f);
         }
      });
      list.addListSelectionListener(e -> update());
      save = new JCheckBox("Save the choice in a .txt file next to the video");
      save.setToolTipText("The next push of this file then needs no search");
      save.setSelected(info.metaFile == null);
      compatibility = new JComboBox<Compatibility>(Compatibility.values());
      compatibility.setSelectedItem(config.push_compatibility);
      compatibility.setToolTipText(pushSettings.COMPATIBILITY_TIP);
      warning.setForeground(Color.RED);
      compatibility.addActionListener(e -> {
         fillEncoders();
         warning.setText(pushSettings.warning(target()));
      });
      warning.setText(pushSettings.warning(target()));
      encoder = new JComboBox<Encoder>();
      encoder.setPrototypeDisplayValue(Encoder.X265);   // the longest
      encoder.setToolTipText("The ones that work on this computer. NVIDIA, Intel and AMD use the graphics hardware, which is faster.");
      encoder.addActionListener(e -> {
         if (! filling && encoder.getSelectedItem() != null)
            wanted = (Encoder)encoder.getSelectedItem();
         showCaptions();
      });
      quality = new JSpinner(new SpinnerNumberModel(Math.max(Encoder.BEST, Math.min(Encoder.WORST, config.push_quality)),
         Encoder.BEST, Encoder.WORST, 1));
      quality.setToolTipText("Constant quality, like CRF: " + Encoder.BEST + " is the best, " + Encoder.WORST + " the smallest");
      fillEncoders();
      status = new JLabel(" ");

      if (! isTivo) {
         JButton search = new JButton("Search");
         search.addActionListener(e -> searchTitle());
         title.addActionListener(e -> searchTitle());
         JPanel row = new JPanel(new BorderLayout(5, 0));
         row.add(title, BorderLayout.CENTER);
         row.add(search, BorderLayout.EAST);
         p.add(new JLabel("Title"));
         p.add(row);
         p.add(new JLabel("Series or movie"));
         p.add(titles, "wmin 0");
         titles.addActionListener(e -> {
            if (! filling)
               listPrograms();
         });
         JButton show = new JButton("Show episodes");
         show.addActionListener(e -> listPrograms());
         season.addActionListener(e -> listPrograms());
         row = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
         row.add(season);
         row.add(new JLabel("  "));
         row.add(show);
         p.add(new JLabel("Season"));
         p.add(row);
         JScrollPane scroll = new JScrollPane(list);
         scroll.setPreferredSize(new Dimension(700, scroll.getPreferredSize().height));
         p.add(new JLabel("Which is it?"), "top");
         p.add(scroll, "grow, push");
         p.add(save, "skip 1");
         p.add(new JLabel("Compatibility"));
         p.add(compatibility, "growx 0");
         p.add(warning, "skip 1");
         row = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
         row.add(encoder);
         row.add(new JLabel("   Quality "));
         row.add(quality);
         row.add(new JLabel("   Lower looks better and takes more space"));
         p.add(new JLabel("If converted"));
         p.add(row);
         p.add(new JLabel("Only for video that these TiVos cannot play, other video is copied as it is. 20 is good for most."), "skip 1");
         p.add(captions, "skip 1");
      } else {
         p.add(new JLabel("A .TiVo file has its own show details. It only plays on TiVos with the same media access key."), "span");
         if (isForeign(video)) {
            JLabel warning = new JLabel("This file seems to have another media access key than the one in kmttg, so it probably will not play.");
            warning.setForeground(Color.RED);
            p.add(warning, "span");
         }
      }
      p.add(status, "span, wmin 0");

      push = new JButton("Push");
      push.addActionListener(e -> submit());
      JButton cancel = new JButton("Cancel");
      cancel.addActionListener(e -> close());
      JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 5, 5));
      buttons.add(push);
      buttons.add(cancel);
      JPanel root = new JPanel(new BorderLayout());
      root.add(SwingUtil.scrollPane(p), BorderLayout.CENTER);
      root.add(buttons, BorderLayout.SOUTH);
      dialog.getContentPane().add(root);
      dialog.getRootPane().setDefaultButton(isTivo ? push : null);
      dialog.pack();
      dialog.setLocationRelativeTo(frame);
      update();
      return dialog;
   }

   private void showCaptions() {
      Encoder e = (Encoder)encoder.getSelectedItem();
      captions.setText(e != null && e.losesCaptions() ? "Converted video will have no closed captions. The CPU encoders keep them." : " ");
   }

   private Compatibility target() {
      return (Compatibility)compatibility.getSelectedItem();
   }

   /** HEVC can only be chosen if it can be watched. */
   private void fillEncoders() {
      List<Encoder> found = new ArrayList<Encoder>();
      for (Encoder e : encoders != null ? encoders : Arrays.asList(Encoder.X264, wanted.h264(), wanted)) {
         if ((target().hevc || ! e.hevc) && ! found.contains(e))
            found.add(e);
      }
      filling = true;
      encoder.setModel(new DefaultComboBoxModel<Encoder>(found.toArray(new Encoder[0])));
      encoder.setSelectedItem(found.contains(wanted) ? wanted : found.contains(wanted.h264()) ? wanted.h264() : Encoder.X264);
      filling = false;
   }

   private void checkEncoders() {
      if (isTivo)
         return;
      new Thread(() -> {
         List<Encoder> found = EncoderCheck.available(config.ffmpeg);
         SwingUtil.runLater(() -> showEncoders(found));
      }, "pushToTivo encoders").start();
   }

   void showEncoders(List<Encoder> found) {
      encoders = found;
      fillEncoders();
   }

   private static boolean isForeign(File tivoFile) {
      try {
         return ! MakCheck.seemsToFit(tivoFile, config.MAK);
      } catch (Exception e) {
         log.error("Cannot read " + tivoFile + ": " + e.getMessage());
         return false;
      }
   }

   private void close() {
      query++;
      dialog.setVisible(false);
   }

   private static String describe(IdSearch.Title t) {
      String s = t.title + (t.movie ? " - movie" : " - series") + (t.year > 0 ? " " + t.year : "");
      return t.description.isEmpty() ? s : s + ": " + t.description;
   }

   static String describe(IdSearch.Program p) {
      if (p.parent.movie)
         return p.parent.title + (p.year > 0 ? " (" + p.year + ")" : "") + " - movie";
      String s = p.parent.title;
      if (p.season >= 0 && p.episode >= 0)
         s += String.format(" - s%02de%02d", p.season, p.episode);
      if (! p.episodeTitle.isEmpty())
         s += " - " + p.episodeTitle;
      else if (! p.isEpisode)
         s += " - no particular episode";
      return p.airDate.isEmpty() ? s : s + " (" + p.airDate + ")";
   }

   // Two versions of a series can have the same episode: then only the description tells them apart, by its language
   String line(IdSearch.Program p) {
      String s = describe(p);
      for (int i = 0; i < programs.getSize(); ++i) {
         Object other = programs.get(i);
         if (other != p && other instanceof IdSearch.Program && describe((IdSearch.Program)other).equals(s))
            return s + ": " + (p.description.isEmpty() ? p.seriesId : p.description);
      }
      return s;
   }

   private static String describe(VideoInfo v) {
      String s = v.title;
      if (v.movie)
         return s + (v.year > 0 ? " (" + v.year + ")" : "") + " - movie";
      if (v.hasEpisodeNumber())
         s += String.format(" - s%02de%02d", v.season, v.episode);
      return v.episodeTitle.isEmpty() ? s : s + " - " + v.episodeTitle;
   }

   private <T> void ask(String message, final Query<T> q, final Answer<T> answer) {
      final int mine = ++query;
      final String name = (String)tivo.getSelectedItem();
      status.setText(message);
      new Thread(() -> {
         T result = null;
         String error = null;
         try {
            Remote r = new Remote(name);
            try {
               if (! r.success)
                  error = "Cannot connect to " + name;
               else
                  result = q.ask(new IdSearch(r, () -> query != mine));
            } finally {
               if (r.success)
                  r.disconnect();
            }
         } catch (Exception e) {
            log.error("pushToTivo - " + e.getMessage());
            error = "The search failed: " + e.getMessage();
         }
         final T found = result;
         final String problem = error;
         SwingUtil.runLater(() -> {
            if (query != mine)
               return;
            status.setText(problem == null ? " " : problem);
            if (problem == null)
               answer.show(found);
         });
      }, "pushToTivo").start();
   }

   /** First search, by what the metadata file or the file name says. */
   private void lookup() {
      if (isTivo)
         return;
      fillPrograms(new ArrayList<IdSearch.Program>());
      if (fromFile != null) {
         list.setSelectedIndex(0);
         status.setText("The ids come from the metadata file.");
         return;
      }
      ask("Searching for " + info.title + " ...", s -> s.lookup(info), this::showResult);
   }

   void showResult(IdSearch.Result r) {
      fillTitles(r.titles);
      fillPrograms(r.programs);
      if (r.clear != null) {
         list.setSelectedValue(r.clear, true);
         status.setText("Found. Please check that it is the right one.");
      } else if (! r.programs.isEmpty()) {
         status.setText("Not certain which one it is. Please choose.");
      } else if (! r.titles.isEmpty()) {
         status.setText("Episode not found. Choose the series and season, or change the title and search again.");
      } else {
         status.setText("Nothing found. Change the title and search again.");
      }
   }

   private void searchTitle() {
      final String text = title.getText().trim();
      if (text.isEmpty())
         return;
      ask("Searching for " + text + " ...", s -> {
         VideoInfo v = info.withTitle(text);
         IdSearch.Result r = s.lookup(v);
         if (r.programs.isEmpty()) {
            // The file can be a movie that looks like a show, or the other way around
            v.movie = ! v.movie;
            IdSearch.Result other = s.lookup(v);
            if (! other.programs.isEmpty())
               r = other;
         }
         return r;
      }, this::showResult);
   }

   private void listPrograms() {
      final IdSearch.Title t = (IdSearch.Title)titles.getSelectedItem();
      if (t == null)
         return;
      final String n = season.getText().trim();
      if (! n.isEmpty() && ! n.matches("\\d{1,4}")) {
         status.setText("The season has to be a number, or empty.");
         return;
      }
      ask("Getting the list ...", s -> s.programs(t, t.movie || n.isEmpty() ? -1 : Integer.parseInt(n)), found -> {
         fillPrograms(found);
         if (found.isEmpty())
            status.setText(n.isEmpty() ? "The TiVo has no episodes of this." : "The TiVo has no season " + n + " of this.");
         else if (n.isEmpty() && ! t.movie)
            status.setText("This is only a part of the episodes. Fill in a season to see all of it.");
         if (found.size() == 1)
            list.setSelectedIndex(fromFile == null ? 0 : 1);
      });
   }

   private void fillTitles(List<IdSearch.Title> found) {
      filling = true;
      titles.setModel(new DefaultComboBoxModel<IdSearch.Title>(found.toArray(new IdSearch.Title[0])));
      filling = false;
   }

   private void fillPrograms(List<IdSearch.Program> found) {
      programs.clear();
      if (fromFile != null)
         programs.addElement(fromFile);
      for (IdSearch.Program p : found)
         programs.addElement(p);
      programs.addElement(MADE_UP);
      update();
   }

   private void update() {
      if (push != null)
         push.setEnabled(isTivo || list.getSelectedIndex() >= 0);
   }

   /** What the selected line means, as a copy that the job can keep. */
   VideoInfo chosen() {
      VideoInfo v = info.withTitle(info.title);
      Object choice = isTivo ? null : list.getSelectedValue();
      if (choice instanceof IdSearch.Program) {
         ((IdSearch.Program)choice).applyTo(v);
      } else if (choice == MADE_UP) {
         if (! title.getText().trim().isEmpty())
            v.title = title.getText().trim();
         v.seriesId = v.programId = "";
      }
      return v;
   }

   private void submit() {
      VideoInfo v = chosen();
      if (! isTivo && save.isSelected() && list.getSelectedValue() instanceof IdSearch.Program && ! save(v))
         return;
      jobData job = new jobData();
      job.source       = video.getPath();
      job.tivoName     = (String)tivo.getSelectedItem();
      job.type         = "tivopush";
      job.name         = "kmttg";
      job.videoFile    = video.getPath();
      job.pushInfo     = v;
      job.pushCompatibility = target();
      if (! isTivo) {
         job.pushEncoder = (Encoder)encoder.getSelectedItem();
         job.pushQuality = (Integer)quality.getValue();
         if (config.push_encoder != wanted || config.push_quality != job.pushQuality) {
            config.push_encoder = wanted;
            config.push_quality = job.pushQuality;
            config.save();
         }
      }
      jobMonitor.submitNewJob(job);
      close();
   }

   // False if the user wants to go back to the dialog
   private boolean save(VideoInfo v) {
      File f = new File(video.getPath() + ".txt");
      try {
         if (f.exists()) {
            if (! SwingUtil.confirm(dialog, "Push to TiVo", f.getName() + " exists already. Replace it?\n"
                  + "The old one is kept as " + f.getName() + ".bak"))
               return false;
            java.nio.file.Files.move(f.toPath(), new File(f.getPath() + ".bak").toPath(),
               java.nio.file.StandardCopyOption.REPLACE_EXISTING);
         }
         v.writeMeta(f);
         log.warn("Saved TiVo ids in " + f);
      } catch (IOException e) {
         log.error("Could not save " + f + ": " + e.getMessage());
      }
      return true;
   }
}
