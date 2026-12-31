package com.xbanger.pulse;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ComponentName;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.database.Cursor;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.OpenableColumns;
import android.view.MotionEvent;
import android.view.View;
import android.view.animation.OvershootInterpolator;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;
import androidx.media3.common.Player;
import androidx.media3.session.MediaController;
import androidx.media3.session.SessionToken;
import com.google.common.util.concurrent.ListenableFuture;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.json.JSONArray;

public class MainActivity extends Activity {
  private static final int WHITE = 0xFFF1F1F3, BLACK = 0xFF08080A, GREY = 0xFF2A2A2F;
  private final List<String> titles = new ArrayList<>();
  private final Handler tick = new Handler(Looper.getMainLooper());
  private ListenableFuture<MediaController> future;
  private MediaController player;
  private ArrayAdapter<String> adapter;
  private ListView list;
  private TextView now;
  private Button play;
  private SeekBar seek;

  @Override
  protected void onCreate(Bundle state) {
    super.onCreate(state);
    getWindow().setStatusBarColor(BLACK);
    getWindow().setNavigationBarColor(BLACK);
    LinearLayout root = new LinearLayout(this);
    root.setOrientation(LinearLayout.VERTICAL);
    root.setBackgroundColor(BLACK);
    root.setPadding(dp(16), dp(16), dp(16), dp(8));
    root.addView(text("Pulse", 34, WHITE));
    TextView me = text("SAIF AKA XBANGER", 12, 0xFF90909A);
    me.setLetterSpacing(0.25f);
    root.addView(me);
    root.addView(button("+ Add music", true, v -> pick()), box(-1, 0));
    list = new ListView(this);
    list.setDivider(null);
    list.setChoiceMode(ListView.CHOICE_MODE_SINGLE);
    adapter = new ArrayAdapter<>(this, android.R.layout.simple_list_item_activated_1, titles);
    list.setAdapter(adapter);
    list.setOnItemClickListener((a, v, i, id) -> playAt(i));
    list.setOnItemLongClickListener((a, v, i, id) -> {
      confirmRemove(i);
      return true;
    });
    root.addView(list, new LinearLayout.LayoutParams(-1, 0, 1));
    now = text("Nothing playing", 16, WHITE);
    now.setSingleLine(true);
    root.addView(now);
    seek = new SeekBar(this);
    seek.setMax(1000);
    seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
      public void onProgressChanged(SeekBar bar, int value, boolean fromUser) {
        if (fromUser && player != null && player.getDuration() > 0) player.seekTo(player.getDuration() * value / 1000);
      }
      public void onStartTrackingTouch(SeekBar bar) {}
      public void onStopTrackingTouch(SeekBar bar) {}
    });
    root.addView(seek);
    LinearLayout row = new LinearLayout(this);
    row.addView(button("Shuffle", false, v -> shuffle()), box(0, 1));
    row.addView(button("«", false, v -> { if (player != null) player.seekToPreviousMediaItem(); }), box(0, 1));
    play = button("▶", true, v -> toggle());
    row.addView(play, box(0, 1));
    row.addView(button("»", false, v -> { if (player != null) player.seekToNextMediaItem(); }), box(0, 1));
    root.addView(row);
    setContentView(root);
    refresh();

    SessionToken token = new SessionToken(this, new ComponentName(this, PlayerService.class));
    future = new MediaController.Builder(this, token).buildAsync();
    future.addListener(() -> {
      try {
        player = future.get();
      } catch (Exception e) {
        toast("Player could not start");
        return;
      }
      player.addListener(new Player.Listener() {
        @Override
        public void onEvents(Player p, Player.Events events) {
          update();
        }
      });
      update();
    }, this::runOnUiThread);
    tick.post(new Runnable() {
      public void run() {
        if (player != null && player.getDuration() > 0) seek.setProgress((int) (player.getCurrentPosition() * 1000 / player.getDuration()));
        tick.postDelayed(this, 500);
      }
    });
  }

  private void refresh() {
    titles.clear();
    JSONArray all = PlayerService.songs(this);
    for (int i = 0; i < all.length(); i++) titles.add(all.optJSONArray(i).optString(1));
    adapter.notifyDataSetChanged();
  }

  private void save(JSONArray all) {
    getSharedPreferences("pulse", 0).edit().putString("songs", all.toString()).apply();
    refresh();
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
      if (have.add(uri.toString())) all.put(new JSONArray().put(uri.toString()).put(name(uri)));
    }
    save(all);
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

  private void playAt(int i) {
    if (player == null) return;
    player.setMediaItems(PlayerService.items(this), i, 0);
    player.prepare();
    player.play();
  }

  private void toggle() {
    if (player == null) return;
    if (player.isPlaying()) player.pause();
    else if (player.getMediaItemCount() > 0) {
      player.prepare();
      player.play();
    } else if (!titles.isEmpty()) playAt(0);
    else pick();
  }

  private void shuffle() {
    if (player == null) return;
    player.setShuffleModeEnabled(!player.getShuffleModeEnabled());
    toast(player.getShuffleModeEnabled() ? "Shuffle on" : "Shuffle off");
  }

  private void confirmRemove(int i) {
    new AlertDialog.Builder(this)
        .setMessage("Remove " + titles.get(i) + "?")
        .setPositiveButton("Remove", (dialog, which) -> {
          JSONArray all = PlayerService.songs(this);
          all.remove(i);
          save(all);
          if (player != null && i < player.getMediaItemCount()) player.removeMediaItem(i);
        })
        .setNegativeButton("Keep", null)
        .show();
  }

  private void update() {
    boolean has = player.getMediaItemCount() > 0;
    now.setText(has ? player.getMediaMetadata().title : "Nothing playing");
    play.setText(player.isPlaying() ? "❚❚" : "▶");
    if (has) list.setItemChecked(player.getCurrentMediaItemIndex(), true);
  }

  private Button button(String label, boolean light, View.OnClickListener tap) {
    Button b = new Button(this);
    b.setText(label);
    b.setAllCaps(false);
    b.setTextSize(16);
    b.setTextColor(light ? BLACK : WHITE);
    GradientDrawable shape = new GradientDrawable();
    shape.setColor(light ? WHITE : GREY);
    shape.setCornerRadius(dp(40));
    b.setBackground(new RippleDrawable(ColorStateList.valueOf(0x809999A8), shape, null));
    b.setStateListAnimator(null);
    b.setPadding(0, 0, 0, 0);
    b.setOnTouchListener((v, event) -> {
      if (event.getAction() != MotionEvent.ACTION_MOVE) {
        float size = event.getAction() == MotionEvent.ACTION_DOWN ? 0.85f : 1f;
        v.animate().scaleX(size).scaleY(size).setInterpolator(new OvershootInterpolator(4)).setDuration(250);
      }
      return false;
    });
    b.setOnClickListener(tap);
    return b;
  }

  private LinearLayout.LayoutParams box(int width, float weight) {
    LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(width, dp(54), weight);
    p.setMargins(dp(4), dp(8), dp(4), dp(8));
    return p;
  }

  private TextView text(String value, int size, int color) {
    TextView t = new TextView(this);
    t.setText(value);
    t.setTextSize(size);
    t.setTextColor(color);
    return t;
  }

  private int dp(int value) {
    return (int) (value * getResources().getDisplayMetrics().density);
  }

  private void toast(String message) {
    Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
  }

  @Override
  protected void onDestroy() {
    tick.removeCallbacksAndMessages(null);
    MediaController.releaseFuture(future);
    super.onDestroy();
  }
}
