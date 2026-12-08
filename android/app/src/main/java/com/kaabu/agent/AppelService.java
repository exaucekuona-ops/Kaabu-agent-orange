package com.kaabu.agent;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.media.AudioAttributes;
import android.media.RingtoneManager;
import android.net.Uri;
import android.os.Build;
import android.service.notification.StatusBarNotification;
import androidx.annotation.NonNull;
import androidx.core.app.NotificationCompat;
import com.capacitorjs.plugins.pushnotifications.MessagingService;
import com.google.firebase.messaging.RemoteMessage;
import java.util.Map;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

public class AppelService extends MessagingService {
  static final String CANAL = "appels_v3";
  static final String CANAL_MANQUE = "appels_manques";
  static final int ID_APPEL = 7001;
  static final int ID_MANQUE = 7002;
  static final String CANAL_MSG = "messages_v1";
  static final String GROUPE_MSG = "groupe_messages";
  static final java.util.HashMap<String, java.util.ArrayList<String>> HISTO = new java.util.HashMap<>();
  static final long[] VIBRE = new long[] {0, 800, 600, 800, 600, 800};

  @Override
  public void onMessageReceived(@NonNull RemoteMessage message) {
    Map<String, String> d = message.getData();
    String type = d.get("type");
    if ("appel".equals(type)) {
      try { sonner(d); } catch (Exception e) { }
      return;
    }
    if ("appel_fin".equals(type)) {
      try { fin(d); } catch (Exception e) { }
      return;
    }
    if ("message".equals(type)) {
      try { afficherMessage(d); } catch (Exception e) { }
      return;
    }
    super.onMessageReceived(message);
  }

  private void afficherMessage(Map<String, String> d) {
    NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
    if (Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel(CANAL_MSG) == null) {
      NotificationChannel c = new NotificationChannel(CANAL_MSG, "Messages", NotificationManager.IMPORTANCE_HIGH);
      c.setDescription("Messages des discussions");
      c.enableVibration(true);
      nm.createNotificationChannel(c);
    }
    String nom = d.get("nom");
    String texte = d.get("corps");
    if (nom == null) nom = "Nouveau message";
    if (texte == null) texte = "";
    Intent ouvrir = getPackageManager().getLaunchIntentForPackage(getPackageName());
    ouvrir.putExtra("google.message_id", "msg_" + nom.hashCode());
    ouvrir.putExtra("nid", String.valueOf(nom.hashCode()));
    for (Map.Entry<String, String> e : d.entrySet()) ouvrir.putExtra(e.getKey(), e.getValue());
    PendingIntent pi = PendingIntent.getActivity(this, nom.hashCode(), ouvrir, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    NotificationCompat.Builder b = new NotificationCompat.Builder(this, CANAL_MSG)
        .setSmallIcon(R.drawable.ic_notif)
        .setContentTitle(nom)
        .setContentText(texte)
        .setStyle(new NotificationCompat.BigTextStyle().bigText(texte))
        .setAutoCancel(true)
        .setContentIntent(pi)
        .setPriority(NotificationCompat.PRIORITY_HIGH);
    String photo = d.get("photo");
    Bitmap av = photoRonde(photo);
    if (av != null) b.setLargeIcon(av);
    java.util.ArrayList<String> hist = HISTO.get(nom);
    if (hist == null) { hist = new java.util.ArrayList<>(); HISTO.put(nom, hist); }
    boolean actif = false;
    if (Build.VERSION.SDK_INT >= 23) {
      for (StatusBarNotification sbn : nm.getActiveNotifications()) { if (sbn.getId() == nom.hashCode()) actif = true; }
    }
    if (!actif) hist.clear();
    hist.add(texte);
    while (hist.size() > 8) hist.remove(0);
    androidx.core.app.Person.Builder pb = new androidx.core.app.Person.Builder().setName(nom);
    if (av != null) pb.setIcon(androidx.core.graphics.drawable.IconCompat.createWithBitmap(av));
    androidx.core.app.Person pers = pb.build();
    NotificationCompat.MessagingStyle ms = new NotificationCompat.MessagingStyle(new androidx.core.app.Person.Builder().setName("Moi").build());
    for (String t : hist) ms.addMessage(t, System.currentTimeMillis(), pers);
    androidx.core.app.RemoteInput ri = new androidx.core.app.RemoteInput.Builder("reponse").setLabel("Répondre").build();
    Intent rep = new Intent(ouvrir);
    int drap = PendingIntent.FLAG_UPDATE_CURRENT;
    if (Build.VERSION.SDK_INT >= 31) drap = drap | PendingIntent.FLAG_MUTABLE;
    PendingIntent pr = PendingIntent.getActivity(this, nom.hashCode() + 1, rep, drap);
    b.addAction(new NotificationCompat.Action.Builder(R.drawable.ic_notif, "Répondre", pr)
        .addRemoteInput(ri)
        .setShowsUserInterface(true)
        .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_REPLY)
        .build());
    b.setStyle(ms);
    b.setGroup(GROUPE_MSG);
    nm.notify(nom.hashCode(), b.build());
    NotificationCompat.Builder sm = new NotificationCompat.Builder(this, CANAL_MSG)
        .setSmallIcon(R.drawable.ic_notif)
        .setContentTitle("Télécom RDC")
        .setContentText("Nouveaux messages")
        .setGroup(GROUPE_MSG)
        .setGroupSummary(true)
        .setAutoCancel(true)
        .setContentIntent(pi);
    nm.notify(7003, sm.build());
  }

  private Bitmap photoRonde(String adresse) {
    try {
      if (adresse == null || !adresse.startsWith("https://")) return null;
      HttpURLConnection cx = (HttpURLConnection) new URL(adresse).openConnection();
      cx.setConnectTimeout(5000);
      cx.setReadTimeout(5000);
      InputStream in = cx.getInputStream();
      ByteArrayOutputStream bo = new ByteArrayOutputStream();
      byte[] buf = new byte[4096];
      int n;
      while ((n = in.read(buf)) > 0 && bo.size() < 5000000) bo.write(buf, 0, n);
      in.close();
      byte[] oct = bo.toByteArray();
      BitmapFactory.Options o = new BitmapFactory.Options();
      o.inJustDecodeBounds = true;
      BitmapFactory.decodeByteArray(oct, 0, oct.length, o);
      int ech = 1;
      while (o.outWidth / ech > 400) ech *= 2;
      o.inJustDecodeBounds = false;
      o.inSampleSize = ech;
      Bitmap src = BitmapFactory.decodeByteArray(oct, 0, oct.length, o);
      if (src == null) return null;
      int t = Math.min(src.getWidth(), src.getHeight());
      Bitmap out = Bitmap.createBitmap(t, t, Bitmap.Config.ARGB_8888);
      Canvas cv = new Canvas(out);
      Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
      cv.drawCircle(t / 2f, t / 2f, t / 2f, p);
      p.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.SRC_IN));
      cv.drawBitmap(src, (t - src.getWidth()) / 2f, (t - src.getHeight()) / 2f, p);
      return out;
    } catch (Exception e) { return null; }
  }

  private Uri sonnerie() {
    int id = getResources().getIdentifier("sonnerie_appel", "raw", getPackageName());
    if (id != 0) return Uri.parse("android.resource://" + getPackageName() + "/" + id);
    return RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE);
  }

  private void canaux(NotificationManager nm) {
    if (Build.VERSION.SDK_INT < 26) return;
    if (nm.getNotificationChannel(CANAL) == null) {
      NotificationChannel c = new NotificationChannel(CANAL, "Appels entrants", NotificationManager.IMPORTANCE_HIGH);
      c.setDescription("Sonnerie des appels vocaux");
      c.setSound(
          sonnerie(),
          new AudioAttributes.Builder()
              .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
              .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
              .build());
      c.enableVibration(true);
      c.setVibrationPattern(VIBRE);
      c.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
      nm.createNotificationChannel(c);
    }
    if (nm.getNotificationChannel(CANAL_MANQUE) == null) {
      NotificationChannel m = new NotificationChannel(CANAL_MANQUE, "Appels manqu\u00e9s", NotificationManager.IMPORTANCE_DEFAULT);
      nm.createNotificationChannel(m);
    }
  }

  private PendingIntent lien(String id, String act, int code) {
    Intent i = new Intent(this, MainActivity.class);
    i.setAction(Intent.ACTION_VIEW);
    i.setData(Uri.parse("com.kaabu.agent://appel?id=" + Uri.encode(id) + "&act=" + act));
    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
    return PendingIntent.getActivity(this, code, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
  }

  private void sonner(Map<String, String> d) {
    if (MainActivity.visible) return;
    String id = d.get("appel_id");
    if (id == null || id.isEmpty()) return;
    String nom = d.get("nom");
    if (nom == null || nom.isEmpty()) nom = "Appel";
    NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
    canaux(nm);
    PendingIntent ouvrir = lien(id, "ouvrir", 1);
    NotificationCompat.Builder b = new NotificationCompat.Builder(this, CANAL)
        .setSmallIcon(android.R.drawable.sym_call_incoming)
        .setContentTitle(nom)
        .setContentText("Appel vocal entrant")
        .setPriority(NotificationCompat.PRIORITY_MAX)
        .setCategory(NotificationCompat.CATEGORY_CALL)
        .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
        .setSound(sonnerie())
        .setVibrate(VIBRE)
        .setOngoing(true)
        .setAutoCancel(true)
        .setTimeoutAfter(45000)
        .setContentIntent(ouvrir)
        .setFullScreenIntent(ouvrir, true)
        .addAction(0, "Refuser", lien(id, "refuser", 3))
        .addAction(0, "R\u00e9pondre", lien(id, "repondre", 2));
    Notification n = b.build();
    n.flags |= Notification.FLAG_INSISTENT;
    nm.notify(ID_APPEL, n);
  }

  private void fin(Map<String, String> d) {
    NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
    boolean sonnait = false;
    for (StatusBarNotification s : nm.getActiveNotifications()) {
      if (s.getId() == ID_APPEL) sonnait = true;
    }
    nm.cancel(ID_APPEL);
    if (!sonnait) return;
    canaux(nm);
    String nom = d.get("nom");
    if (nom == null || nom.isEmpty()) nom = "Appel";
    Intent li = getPackageManager().getLaunchIntentForPackage(getPackageName());
    if (li == null) return;
    PendingIntent pi = PendingIntent.getActivity(this, 9, li, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    Notification n = new NotificationCompat.Builder(this, CANAL_MANQUE)
        .setSmallIcon(android.R.drawable.sym_call_missed)
        .setContentTitle("Appel manqu\u00e9")
        .setContentText(nom)
        .setAutoCancel(true)
        .setContentIntent(pi)
        .build();
    nm.notify(ID_MANQUE, n);
  }
}
