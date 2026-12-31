package com.xbanger.pulse;

import android.app.Activity;
import android.content.ClipData;
import android.content.ComponentName;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.OpenableColumns;
import android.webkit.JavascriptInterface;
import android.webkit.WebView;
import androidx.media3.common.MediaItem;
import androidx.media3.session.MediaController;
import androidx.media3.session.SessionToken;
import com.google.common.util.concurrent.ListenableFuture;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Shows the web design and passes its buttons to the background player. */
public class MainActivity extends Activity {
  private final Handler tick = new Handler(Looper.getMainLooper());
  private ListenableFuture<MediaController> future;
  private MediaController player;
  private WebView web;
  private String sent;

  @Override
  protected void onCreate(Bundle state) {
    super.onCreate(state);
    getWindow().setStatusBarColor(0xFF08080A);
    getWindow().setNavigationBarColor(0xFF08080A);
    web = new WebView(this);
    web.setBackgroundColor(0xFF08080A);
    web.getSettings().setJavaScriptEnabled(true);
    web.addJavascriptInterface(this, "App");
    web.loadUrl("file:///android_asset/index.html");
    setContentView(web);
    SessionToken token = new SessionToken(this, new ComponentName(this, PlayerService.class));
    future = new MediaController.Builder(this, token).buildAsync();
    future.addListener(() -> {
      try {
        player = future.get();
      } catch (Exception e) {
        player = null;
      }
    }, this::runOnUiThread);
    tick.post(new Runnable() {
      public void run() {
        push();
        tick.postDelayed(this, 250);
      }
    });
  }

  private void push() {
    if (player == null) return;
    try {
      String library = PlayerService.songs(this).toString();
      JSONObject s = new JSONObject();
      if (!library.equals(sent)) {
        s.put("songs", new JSONArray(library));
        sent = library;
      }
      MediaItem item = player.getCurrentMediaItem();
      s.put("cur", item == null ? "" : item.mediaId);
      s.put("on", player.isPlaying());
      s.put("p", player.getCurrentPosition());
      s.put("d", Math.max(0, player.getDuration()));
      s.put("sh", player.getShuffleModeEnabled());
      s.put("rep", player.getRepeatMode());
      web.evaluateJavascript("update(" + s + ")", null);
    } catch (JSONException e) {
      sent = null;
    }
  }

  private void ui(Runnable task) {
    runOnUiThread(() -> {
      if (player != null) task.run();
    });
  }

  @JavascriptInterface public void ready() { runOnUiThread(() -> sent = null); }
  @JavascriptInterface public void add() { runOnUiThread(this::pick); }
  @JavascriptInterface public void play(String id, boolean likedOnly) { ui(() -> start(id, likedOnly)); }
  @JavascriptInterface public void next() { ui(() -> player.seekToNextMediaItem()); }
  @JavascriptInterface public void shuffle() { ui(() -> player.setShuffleModeEnabled(!player.getShuffleModeEnabled())); }
  @JavascriptInterface public void repeat() { ui(() -> player.setRepeatMode((player.getRepeatMode() + 2) % 3)); }
  @JavascriptInterface public void like(String id) { runOnUiThread(() -> change(id, false)); }
  @JavascriptInterface public void remove(String id) { runOnUiThread(() -> change(id, true)); }

  @JavascriptInterface
  public void toggle() {
    ui(() -> {
      if (player.isPlaying()) player.pause();
      else if (player.getMediaItemCount() > 0) {
        player.prepare();
        player.play();
      } else start(null, false);
    });
  }

  @JavascriptInterface
  public void prev() {
    ui(() -> {
      if (player.getCurrentPosition() > 3000) player.seekTo(0);
      else player.seekToPreviousMediaItem();
    });
  }

  @JavascriptInterface
  public void seek(double part) {
    ui(() -> {
      if (player.getDuration() > 0) player.seekTo((long) (player.getDuration() * part));
    });
  }

  private void start(String id, boolean likedOnly) {
    getSharedPreferences("pulse", 0).edit().putBoolean("liked", likedOnly).apply();
    List<MediaItem> list = PlayerService.items(this);
    if (list.isEmpty()) {
      pick();
      return;
    }
    int index = 0;
    for (int i = 0; i < list.size(); i++) if (list.get(i).mediaId.equals(id)) index = i;
    player.setMediaItems(list, index, 0);
    player.prepare();
    player.play();
  }

  private void change(String id, boolean delete) {
    JSONArray all = PlayerService.songs(this);
    for (int i = 0; i < all.length(); i++) {
      JSONArray song = all.optJSONArray(i);
      if (!song.optString(0).equals(id)) continue;
      try {
        if (delete) all.remove(i);
        else song.put(3, !song.optBoolean(3));
      } catch (JSONException e) {
        return;
      }
      break;
    }
    store(all);
    if (delete && player != null) {
      for (int i = 0; i < player.getMediaItemCount(); i++) {
        if (player.getMediaItemAt(i).mediaId.equals(id)) {
          player.removeMediaItem(i);
          break;
        }
      }
    }
  }

  private void store(JSONArray all) {
    getSharedPreferences("pulse", 0).edit().putString("songs", all.toString()).apply();
  }

  private void pick() {
    startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT)
        .addCategory(Intent.CATEGORY_OPENABLE)
        .setType("*/*")
        .putExtra(Intent.EXTRA_MIME_TYPES, new String[] {"audio/*", "video/*"})
        .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true), 1);
  }

  @Override
  protected void onActivityResult(int request, int result, Intent data) {
    if (result != RESULT_OK || data == null) return;
    List<Uri> picked = new ArrayList<>();
    ClipData clip = data.getClipData();
    if (clip == null) picked.add(data.getData());
    else for (int i = 0; i < clip.getItemCount(); i++) picked.add(clip.getItemAt(i).getUri());
    JSONArray all = PlayerService.songs(this);
    Set<String> have = new HashSet<>();
    for (int i = 0; i < all.length(); i++) have.add(all.optJSONArray(i).optString(0));
    for (Uri uri : picked) {
      getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
      if (!have.add(uri.toString())) continue;
      String n = name(uri);
      int dash = n.indexOf(" - ");
      all.put(new JSONArray()
          .put(uri.toString())
          .put(dash > 0 ? n.substring(dash + 3) : n)
          .put(dash > 0 ? n.substring(0, dash) : "Unknown artist")
          .put(false));
    }
    store(all);
  }

  private String name(Uri uri) {
    try (Cursor k = getContentResolver().query(uri, new String[] {OpenableColumns.DISPLAY_NAME}, null, null, null)) {
      if (k != null && k.moveToFirst()) {
        String n = k.getString(0);
        int dot = n.lastIndexOf('.');
        return (dot > 0 ? n.substring(0, dot) : n).replace('_', ' ');
      }
    }
    return "Song";
  }

  @Override
  public void onBackPressed() {
    web.evaluateJavascript("back()", closed -> {
      if (!"true".equals(closed)) moveTaskToBack(true);
    });
  }

  @Override
  protected void onDestroy() {
    tick.removeCallbacksAndMessages(null);
    MediaController.releaseFuture(future);
    web.destroy();
    super.onDestroy();
  }
}
