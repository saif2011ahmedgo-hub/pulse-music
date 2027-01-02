package com.xbanger.pulse;

import android.app.Activity;
import android.content.ClipData;
import android.content.ComponentName;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.MediaMetadataRetriever;
import android.media.ThumbnailUtils;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.OpenableColumns;
import android.webkit.JavascriptInterface;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import androidx.media3.common.MediaItem;
import androidx.media3.session.MediaController;
import androidx.media3.session.SessionToken;
import com.google.common.util.concurrent.ListenableFuture;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Shows the Pulse design (assets/index.html) and connects it to the player. */
public class MainActivity extends Activity {
  private static final int DARK = 0xFF08080A;
  private final Handler tick = new Handler(Looper.getMainLooper());
  private final Runnable beat = new Runnable() {
    public void run() {
      pushState();
      tick.postDelayed(this, 500);
    }
  };
  private WebView web;
  private SharedPreferences prefs;
  private SharedPreferences.OnSharedPreferenceChangeListener watch;
  private ListenableFuture<MediaController> future;
  private MediaController player;
  private String editing;

  @Override
  protected void onCreate(Bundle state) {
    super.onCreate(state);
    getWindow().setStatusBarColor(DARK);
    getWindow().setNavigationBarColor(DARK);
    prefs = PlayerService.prefs(this);
    web = new WebView(this);
    web.setBackgroundColor(DARK);
    web.getSettings().setJavaScriptEnabled(true);
    web.getSettings().setAllowFileAccess(true);
    web.getSettings().setDomStorageEnabled(true);
    web.addJavascriptInterface(this, "App");
    web.setWebViewClient(new WebViewClient() {
      @Override
      public void onPageFinished(WebView view, String url) {
        pushLibrary();
        pushState();
      }
    });
    web.loadUrl("file:///android_asset/index.html");
    setContentView(web);
    watch = (p, key) -> {
      if ("library".equals(key)) pushLibrary();
    };
    prefs.registerOnSharedPreferenceChangeListener(watch);
    future = new MediaController.Builder(this, new SessionToken(this, new ComponentName(this, PlayerService.class))).buildAsync();
    future.addListener(() -> {
      try {
        player = future.get();
      } catch (Exception e) {
        return;
      }
      pushState();
    }, this::runOnUiThread);
  }

  @Override
  protected void onStart() {
    super.onStart();
    tick.post(beat);
  }

  @Override
  protected void onStop() {
    tick.removeCallbacks(beat);
    super.onStop();
  }

  @Override
  protected void onDestroy() {
    prefs.unregisterOnSharedPreferenceChangeListener(watch);
    MediaController.releaseFuture(future);
    web.destroy();
    super.onDestroy();
  }

  @Override
  public void onBackPressed() {
    web.evaluateJavascript("back()", handled -> {
      if (!"true".equals(handled)) moveTaskToBack(true);
    });
  }

  private void pushLibrary() {
    web.evaluateJavascript("onLibrary(" + PlayerService.songs(this) + ")", null);
  }

  private void pushState() {
    if (player == null) return;
    MediaItem m = player.getCurrentMediaItem();
    try {
      JSONObject s = new JSONObject()
          .put("id", m == null ? "" : m.mediaId)
          .put("playing", player.isPlaying())
          .put("pos", player.getCurrentPosition())
          .put("dur", Math.max(0, player.getDuration()))
          .put("shuffle", prefs.getBoolean("shuffle", false))
          .put("repeat", prefs.getInt("repeat", 0))
          .put("speed", player.getPlaybackParameters().speed);
      web.evaluateJavascript("onState(" + s + ")", null);
    } catch (JSONException e) {
      // nothing to show
    }
  }

  @JavascriptInterface
  public void add() {
    runOnUiThread(() -> startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT)
        .addCategory(Intent.CATEGORY_OPENABLE)
        .setType("*/*")
        .putExtra(Intent.EXTRA_MIME_TYPES, new String[] {"audio/*", "video/*"})
        .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true), 1));
  }

  @JavascriptInterface
  public void image(String id) {
    editing = id;
    runOnUiThread(() -> startActivityForResult(new Intent(Intent.ACTION_GET_CONTENT).setType("image/*"), 2));
  }

  @JavascriptInterface
  public void play(String id, String ids) {
    runOnUiThread(() -> {
      prefs.edit().putString("queue", ids).apply();
      if (player == null) return;
      List<MediaItem> list = PlayerService.queue(this);
      for (int i = 0; i < list.size(); i++) {
        if (list.get(i).mediaId.equals(id)) {
          player.setMediaItems(list, i, 0);
          player.prepare();
          player.play();
          return;
        }
      }
    });
  }

  @JavascriptInterface
  public void control(String what, double value) {
    runOnUiThread(() -> {
      if (what.equals("shuffle")) {
        prefs.edit().putBoolean("shuffle", !prefs.getBoolean("shuffle", false)).apply();
      } else if (what.equals("repeat")) {
        prefs.edit().putInt("repeat", (prefs.getInt("repeat", 0) + 1) % 3).apply();
      } else if (player == null) {
        return;
      } else if (what.equals("next")) {
        player.seekToNextMediaItem();
      } else if (what.equals("prev")) {
        if (player.getCurrentPosition() > 3000) player.seekTo(0);
        else player.seekToPreviousMediaItem();
      } else if (what.equals("seek")) {
        if (player.getDuration() > 0) player.seekTo((long) (player.getDuration() * value));
      } else if (player.isPlaying()) {
        player.pause();
      } else {
        player.prepare();
        player.play();
      }
      pushState();
    });
  }

  @JavascriptInterface
  public void speed(double value) {
    runOnUiThread(() -> {
      if (player != null) player.setPlaybackSpeed((float) value);
    });
  }

  @JavascriptInterface
  public void sleep(int minutes) {
    runOnUiThread(() -> prefs.edit().putLong("sleep", minutes > 0 ? System.currentTimeMillis() + minutes * 60000L : 0).apply());
  }

  @JavascriptInterface
  public void like(String id) {
    runOnUiThread(() -> PlayerService.change(this, id, "liked", null));
  }

  @JavascriptInterface
  public void remove(String id) {
    runOnUiThread(() -> PlayerService.change(this, id, null, null));
  }

  @JavascriptInterface
  public void rename(String id, String title, String artist) {
    runOnUiThread(() -> {
      if (!title.isEmpty()) PlayerService.change(this, id, "t", title);
      PlayerService.change(this, id, "a", artist.isEmpty() ? "Unknown artist" : artist);
    });
  }

  @Override
  protected void onActivityResult(int request, int result, Intent data) {
    if (result != RESULT_OK || data == null) return;
    if (request == 2) {
      try (InputStream in = getContentResolver().openInputStream(data.getData())) {
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inSampleSize = 2;
        String path = store(BitmapFactory.decodeStream(in, null, options));
        if (!path.isEmpty()) PlayerService.change(this, editing, "img", path);
      } catch (IOException e) {
        // keep the old picture
      }
      return;
    }
    List<Uri> picked = new ArrayList<>();
    ClipData clip = data.getClipData();
    if (clip == null) picked.add(data.getData());
    else for (int i = 0; i < clip.getItemCount(); i++) picked.add(clip.getItemAt(i).getUri());
    new Thread(() -> {
      List<JSONObject> found = new ArrayList<>();
      for (Uri uri : picked) {
        try {
          getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
          String n = name(uri);
          int dash = n.indexOf(" - ");
          found.add(new JSONObject()
              .put("id", uri.toString())
              .put("t", dash > 0 ? n.substring(dash + 3) : n)
              .put("a", dash > 0 ? n.substring(0, dash) : "Unknown artist")
              .put("img", cover(uri))
              .put("liked", false));
        } catch (JSONException | SecurityException e) {
          // skip a file that cannot be read
        }
      }
      runOnUiThread(() -> {
        JSONArray all = PlayerService.songs(this);
        Set<String> have = new HashSet<>();
        for (int i = 0; i < all.length(); i++) have.add(all.optJSONObject(i).optString("id"));
        for (JSONObject s : found) if (have.add(s.optString("id"))) all.put(s);
        PlayerService.save(this, all);
      });
    }).start();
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

  // the picture saved inside the file, or a frame of the video
  private String cover(Uri uri) {
    MediaMetadataRetriever reader = new MediaMetadataRetriever();
    try {
      reader.setDataSource(this, uri);
      byte[] picture = reader.getEmbeddedPicture();
      return store(picture != null ? BitmapFactory.decodeByteArray(picture, 0, picture.length) : reader.getFrameAtTime(5000000));
    } catch (Exception e) {
      return "";
    } finally {
      try {
        reader.release();
      } catch (Exception e) {
        // already closed
      }
    }
  }

  private String store(Bitmap picture) throws IOException {
    if (picture == null) return "";
    File file = new File(getFilesDir(), "cover" + System.nanoTime() + ".jpg");
    try (FileOutputStream out = new FileOutputStream(file)) {
      ThumbnailUtils.extractThumbnail(picture, 512, 512).compress(Bitmap.CompressFormat.JPEG, 85, out);
    }
    return file.getAbsolutePath();
  }
}
