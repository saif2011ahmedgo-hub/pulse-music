package com.xbanger.pulse;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import androidx.media3.common.AudioAttributes;
import androidx.media3.common.C;
import androidx.media3.common.ForwardingPlayer;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MediaMetadata;
import androidx.media3.common.Player;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.session.MediaSession;
import androidx.media3.session.MediaSessionService;
import com.google.common.util.concurrent.Futures;
import com.google.common.util.concurrent.ListenableFuture;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;

/** Plays in the background and answers earphone buttons. */
public class PlayerService extends MediaSessionService {
  private MediaSession session;

  static JSONArray songs(Context c) {
    try {
      return new JSONArray(c.getSharedPreferences("pulse", 0).getString("songs", "[]"));
    } catch (Exception e) {
      return new JSONArray();
    }
  }

  static List<MediaItem> items(Context c) {
    boolean likedOnly = c.getSharedPreferences("pulse", 0).getBoolean("liked", false);
    JSONArray all = songs(c);
    List<MediaItem> out = new ArrayList<>();
    for (int i = 0; i < all.length(); i++) {
      JSONArray s = all.optJSONArray(i);
      if (likedOnly && !s.optBoolean(3)) continue;
      out.add(new MediaItem.Builder()
          .setMediaId(s.optString(0))
          .setUri(s.optString(0))
          .setMediaMetadata(new MediaMetadata.Builder().setTitle(s.optString(1)).setArtist(s.optString(2, "Pulse")).build())
          .build());
    }
    return out;
  }

  @Override
  public void onCreate() {
    super.onCreate();
    ExoPlayer exo = new ExoPlayer.Builder(this)
        .setAudioAttributes(AudioAttributes.DEFAULT, true)
        .setHandleAudioBecomingNoisy(true)
        .setWakeMode(C.WAKE_MODE_LOCAL)
        .build();
    // videos play as sound only
    exo.setTrackSelectionParameters(exo.getTrackSelectionParameters().buildUpon()
        .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true).build());
    exo.setRepeatMode(Player.REPEAT_MODE_ALL);
    SharedPreferences prefs = getSharedPreferences("pulse", 0);
    List<MediaItem> list = items(this);
    int index = prefs.getInt("index", 0);
    if (index < list.size()) exo.setMediaItems(list, index, prefs.getLong("pos", 0));
    exo.addListener(new Player.Listener() {
      @Override
      public void onEvents(Player p, Player.Events events) {
        prefs.edit().putInt("index", p.getCurrentMediaItemIndex()).putLong("pos", p.getCurrentPosition()).apply();
      }
    });
    // "previous" always goes back a song
    Player player = new ForwardingPlayer(exo) {
      @Override
      public void seekToPrevious() {
        seekToPreviousMediaItem();
      }
    };
    session = new MediaSession.Builder(this, player).setCallback(new MediaSession.Callback() {
      @Override
      public ListenableFuture<List<MediaItem>> onAddMediaItems(MediaSession s, MediaSession.ControllerInfo who, List<MediaItem> in) {
        List<MediaItem> out = new ArrayList<>();
        for (MediaItem m : in) out.add(m.buildUpon().setUri(m.mediaId).build());
        return Futures.immediateFuture(out);
      }
    }).build();
  }

  @Override
  public MediaSession onGetSession(MediaSession.ControllerInfo who) {
    return session;
  }

  @Override
  public void onTaskRemoved(Intent root) {
    Player p = session.getPlayer();
    if (!p.getPlayWhenReady() || p.getMediaItemCount() == 0) stopSelf();
  }

  @Override
  public void onDestroy() {
    session.getPlayer().release();
    session.release();
    session = null;
    super.onDestroy();
  }
}
