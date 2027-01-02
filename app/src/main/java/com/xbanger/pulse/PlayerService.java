package com.xbanger.pulse;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Bundle;
import androidx.media3.common.*;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.session.*;
import com.google.common.collect.ImmutableList;
import com.google.common.util.concurrent.Futures;
import com.google.common.util.concurrent.ListenableFuture;
import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Plays in the background, draws the notification and answers earphone buttons. */
public class PlayerService extends MediaSessionService {
  private static final SessionCommand LIKE = new SessionCommand("like", Bundle.EMPTY);
  private static final SessionCommand REPEAT = new SessionCommand("repeat", Bundle.EMPTY);
  private ExoPlayer exo;
  private MediaSession session;
  private final android.os.Handler clock = new android.os.Handler(android.os.Looper.getMainLooper());
  private final Runnable nap = () -> exo.pause();
  private SharedPreferences prefs;
  private SharedPreferences.OnSharedPreferenceChangeListener watch;

  static SharedPreferences prefs(Context c) {
    return c.getSharedPreferences("pulse", 0);
  }

  static JSONArray songs(Context c) {
    SharedPreferences p = prefs(c);
    try {
      if (p.contains("library")) return new JSONArray(p.getString("library", "[]"));
      // songs added in the first version
      JSONArray old = new JSONArray(p.getString("songs", "[]")), out = new JSONArray();
      for (int i = 0; i < old.length(); i++) {
        JSONArray s = old.getJSONArray(i);
        out.put(new JSONObject().put("id", s.getString(0)).put("t", s.getString(1))
            .put("a", "Unknown artist").put("img", "").put("liked", false));
      }
      return out;
    } catch (JSONException e) {
      return new JSONArray();
    }
  }

  static void save(Context c, JSONArray all) {
    prefs(c).edit().putString("library", all.toString()).apply();
  }

  // key null removes the song; value null flips a true/false field
  static void change(Context c, String id, String key, Object value) {
    JSONArray all = songs(c);
    for (int i = 0; i < all.length(); i++) {
      JSONObject s = all.optJSONObject(i);
      if (!s.optString("id").equals(id)) continue;
      try {
        if (key == null) all.remove(i);
        else s.put(key, value == null ? (Object) !s.optBoolean(key) : value);
      } catch (JSONException e) {
        return;
      }
      save(c, all);
      return;
    }
  }

  private static MediaItem item(JSONObject s) {
    MediaMetadata.Builder info = new MediaMetadata.Builder().setTitle(s.optString("t")).setArtist(s.optString("a"));
    String img = s.optString("img");
    if (!img.isEmpty()) info.setArtworkUri(Uri.fromFile(new File(img)));
    return new MediaItem.Builder().setMediaId(s.optString("id")).setUri(s.optString("id"))
        .setMediaMetadata(info.build()).build();
  }

  static List<MediaItem> queue(Context c) {
    JSONArray all = songs(c);
    Map<String, JSONObject> byId = new LinkedHashMap<>();
    for (int i = 0; i < all.length(); i++) byId.put(all.optJSONObject(i).optString("id"), all.optJSONObject(i));
    List<MediaItem> out = new ArrayList<>();
    try {
      JSONArray ids = new JSONArray(prefs(c).getString("queue", "[]"));
      for (int i = 0; i < ids.length(); i++) {
        JSONObject s = byId.get(ids.optString(i));
        if (s != null) out.add(item(s));
      }
    } catch (JSONException e) {
      out.clear();
    }
    if (out.isEmpty()) for (JSONObject s : byId.values()) out.add(item(s));
    return out;
  }

  @Override
  public void onCreate() {
    super.onCreate();
    prefs = prefs(this);
    DefaultMediaNotificationProvider note = new DefaultMediaNotificationProvider.Builder(this).build();
    note.setSmallIcon(R.drawable.bars);
    setMediaNotificationProvider(note);
    exo = new ExoPlayer.Builder(this)
        .setAudioAttributes(AudioAttributes.DEFAULT, true)
        .setHandleAudioBecomingNoisy(true)
        .setWakeMode(C.WAKE_MODE_LOCAL)
        .build();
    // videos play as sound only
    exo.setTrackSelectionParameters(exo.getTrackSelectionParameters().buildUpon()
        .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true).build());
    modes();
    List<MediaItem> list = queue(this);
    String last = prefs.getString("last", "");
    long pos = prefs.getLong("pos", 0);
    if (!list.isEmpty()) exo.setMediaItems(list);
    for (int i = 0; i < list.size(); i++) {
      if (list.get(i).mediaId.equals(last)) exo.seekTo(i, pos);
    }
    exo.addListener(new Player.Listener() {
      @Override
      public void onEvents(Player p, Player.Events events) {
        MediaItem m = p.getCurrentMediaItem();
        if (m != null) prefs.edit().putString("last", m.mediaId).putLong("pos", p.getCurrentPosition()).apply();
        if (events.contains(Player.EVENT_MEDIA_ITEM_TRANSITION)) buttons();
      }

      @Override
      public void onMediaItemTransition(MediaItem m, int reason) {
        // with repeat off, stop when the list starts over
        boolean auto = reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO
            || reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT;
        if (auto && prefs.getInt("repeat", 0) == 0 && exo.getCurrentMediaItemIndex()
            == exo.getCurrentTimeline().getFirstWindowIndex(exo.getShuffleModeEnabled())) exo.pause();
      }
    });
    // "previous" from earphones always goes back a song
    Player player = new ForwardingPlayer(exo) {
      @Override
      public void seekToPrevious() {
        seekToPreviousMediaItem();
      }
    };
    Intent open = new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
    session = new MediaSession.Builder(this, player)
        .setSessionActivity(PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE))
        .setCallback(new MediaSession.Callback() {
          @Override
          public MediaSession.ConnectionResult onConnect(MediaSession s, MediaSession.ControllerInfo who) {
            return new MediaSession.ConnectionResult.AcceptedResultBuilder(s)
                .setAvailableSessionCommands(MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS.buildUpon()
                    .add(LIKE).add(REPEAT).build())
                .build();
          }

          @Override
          public ListenableFuture<SessionResult> onCustomCommand(MediaSession s, MediaSession.ControllerInfo who, SessionCommand command, Bundle args) {
            if (command.customAction.equals("repeat")) {
              prefs.edit().putInt("repeat", (prefs.getInt("repeat", 0) + 1) % 3).apply();
            } else if (exo.getCurrentMediaItem() != null) {
              change(PlayerService.this, exo.getCurrentMediaItem().mediaId, "liked", null);
            }
            return Futures.immediateFuture(new SessionResult(SessionResult.RESULT_SUCCESS));
          }

          @Override
          public ListenableFuture<List<MediaItem>> onAddMediaItems(MediaSession s, MediaSession.ControllerInfo who, List<MediaItem> in) {
            List<MediaItem> out = new ArrayList<>();
            for (MediaItem m : in) out.add(m.buildUpon().setUri(m.mediaId).build());
            return Futures.immediateFuture(out);
          }
        })
        .build();
    buttons();
    watch = (p, key) -> {
      if ("sleep".equals(key)) {
        clock.removeCallbacks(nap);
        long wait = p.getLong("sleep", 0) - System.currentTimeMillis();
        if (wait > 0) clock.postDelayed(nap, wait);
      } else if ("library".equals(key)) {
        sync();
      } else if ("repeat".equals(key) || "shuffle".equals(key)) {
        modes();
        buttons();
      }
    };
    prefs.registerOnSharedPreferenceChangeListener(watch);
  }

  private void modes() {
    exo.setRepeatMode(prefs.getInt("repeat", 0) == 2 ? Player.REPEAT_MODE_ONE : Player.REPEAT_MODE_ALL);
    exo.setShuffleModeEnabled(prefs.getBoolean("shuffle", false));
  }

  // keeps the playing list in step with renames, new images and deletes
  private void sync() {
    Map<String, JSONObject> byId = new HashMap<>();
    JSONArray all = songs(this);
    for (int i = 0; i < all.length(); i++) byId.put(all.optJSONObject(i).optString("id"), all.optJSONObject(i));
    Set<String> have = new HashSet<>();
    for (int i = exo.getMediaItemCount() - 1; i >= 0; i--) {
      MediaItem m = exo.getMediaItemAt(i);
      JSONObject s = byId.get(m.mediaId);
      have.add(m.mediaId);
      if (s == null) exo.removeMediaItem(i);
      else if (!item(s).mediaMetadata.equals(m.mediaMetadata)) exo.replaceMediaItem(i, item(s));
    }
    for (MediaItem m : queue(this)) {
      if (!have.contains(m.mediaId)) exo.addMediaItem(m);
    }
    buttons();
  }

  private void buttons() {
    if (session == null) return;
    boolean liked = false;
    MediaItem m = exo.getCurrentMediaItem();
    JSONArray all = songs(this);
    for (int i = 0; m != null && i < all.length(); i++) {
      JSONObject s = all.optJSONObject(i);
      if (s.optString("id").equals(m.mediaId)) liked = s.optBoolean("liked");
    }
    int r = prefs.getInt("repeat", 0);
    session.setCustomLayout(ImmutableList.of(
        button("Like", liked ? R.drawable.liked : R.drawable.like, LIKE),
        button("Repeat", r == 2 ? R.drawable.repeat_one : r == 1 ? R.drawable.repeat : R.drawable.repeat_off, REPEAT)));
  }

  private static CommandButton button(String name, int icon, SessionCommand command) {
    return new CommandButton.Builder().setDisplayName(name).setIconResId(icon).setSessionCommand(command).build();
  }

  @Override
  public MediaSession onGetSession(MediaSession.ControllerInfo who) {
    return session;
  }

  @Override
  public void onTaskRemoved(Intent root) {
    if (!exo.getPlayWhenReady() || exo.getMediaItemCount() == 0) stopSelf();
  }

  @Override
  public void onDestroy() {
    prefs.unregisterOnSharedPreferenceChangeListener(watch);
    session.release();
    session = null;
    clock.removeCallbacks(nap);
    exo.release();
    super.onDestroy();
  }
}
