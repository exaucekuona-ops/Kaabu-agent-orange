package com.kaabu.agent;

import android.content.Intent;
import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.VpnService;
import android.os.Build;
import android.os.ParcelFileDescriptor;
import libv2ray.CoreCallbackHandler;
import libv2ray.CoreController;
import libv2ray.Libv2ray;
import org.json.JSONObject;

public class XrayService extends VpnService {
  private static volatile String etat = "deconnecte";
  private static volatile long debut = 0;
  private static volatile long baseTx = 0;
  private static volatile long baseRx = 0;
  private static final String CANAL = "exauchvpn_canal";
  private CoreController ctrl = null;
  private ParcelFileDescriptor tun = null;

  public static String etat() { return etat; }
  private static final StringBuilder LOG = new StringBuilder();
  static void jlog(String m) {
    synchronized (LOG) {
      LOG.append(new java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(new java.util.Date())).append(" ").append(m).append("\n");
      if (LOG.length() > 4000) { LOG.delete(0, LOG.length() - 3000); }
    }
  }
  public static String journal() { synchronized (LOG) { return LOG.toString(); } }

  private ConnectivityManager cm = null;
  private ConnectivityManager.NetworkCallback netCb = null;
  private volatile boolean relance = false;
  private Network dernierReseau = null;
  private String cfgSave = null;

  // --- tunnel DNS de secours (dnstt), utilise quand le port 443 est bloque ---
  private static volatile Process dnsttProc = null;
    private static String dnsttIp = "";
    private static String dnsttDomaine = null;
    private static String dnsttCle = "";
  private static final int DNSTT_PORT = 18530;

  private void surveillerReseau() {
    if (Build.VERSION.SDK_INT < 24) { return; }
    try {
      cm = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
      netCb = new ConnectivityManager.NetworkCallback() {
        @Override
        public void onAvailable(Network n) {
          Network avant = dernierReseau;
          dernierReseau = n;
          if (avant == null || avant.equals(n)) { return; }
          if (!"connecte".equals(etat) || relance) { return; }
          relance = true; jlog("Reseau change : reconnexion");
          new Thread(new Runnable() {
            public void run() {
              try { nettoyer(); etat = "connexion"; demarrer(cfgSave); } finally { relance = false; }
            }
          }).start();
        }
      };
      cm.registerDefaultNetworkCallback(netCb);
    } catch (Throwable e) { netCb = null; }
  }

  private void arreterReseau() {
    try { if (cm != null && netCb != null) { cm.unregisterNetworkCallback(netCb); } } catch (Throwable e) { }
    netCb = null; dernierReseau = null;
  }
  public static long duree() {
    if (etat.equals("connecte") && debut > 0) { return (System.currentTimeMillis() - debut) / 1000; }
    return 0;
  }
  public static String octets() {
    try {
      if (debut <= 0) { return "0,0"; }
      int u = android.os.Process.myUid();
      long tx = android.net.TrafficStats.getUidTxBytes(u);
      long rx = android.net.TrafficStats.getUidRxBytes(u);
      if (tx < 0 || rx < 0) { return "0,0"; }
      return Math.max(0, tx - baseTx) + "," + Math.max(0, rx - baseRx);
    } catch (Throwable e) { return "0,0"; }
  }

  public static String config(String ip, String port, String uuid, String sni, String chemin) {
    return config(ip, port, uuid, sni, chemin, "", "");
  }

  public static String config(String ip, String port, String uuid, String sni, String chemin, String hote, String empreinte) {
    String pin = empreinte == null ? "" : empreinte.replaceAll("[^0-9a-fA-F]", "").toLowerCase();
    if (pin.length() == 0) { pin = "c71509e8a9f5009b79463792558c440eaf708a988a749a7a6620fae88c982143"; }
    if (pin.length() != 64) { throw new IllegalArgumentException("empreinte invalide (64 caracteres hexa)"); }
    String h = sni.length() > 0 ? sni : ip;
    String p = chemin == null ? "" : chemin.trim(); if (p.length() == 0) { throw new IllegalArgumentException("Chemin WebSocket vide : remplis le champ Chemin du VPN (ex: /vpnjantit)"); } if (!p.startsWith("/")) { p = "/" + p; }
    return "{\"log\":{\"loglevel\":\"warning\"},"
      + "\"dns\":{\"servers\":[\"tcp://1.1.1.1\",\"tcp://8.8.8.8\"]},"
      + "\"inbounds\":[{\"tag\":\"tun\",\"protocol\":\"tun\",\"settings\":{\"name\":\"xray0\",\"MTU\":1200},\"sniffing\":{\"enabled\":true,\"destOverride\":[\"http\",\"tls\",\"quic\"]}}],"
      + "\"outbounds\":[{\"tag\":\"proxy\",\"protocol\":\"vless\",\"settings\":{\"vnext\":[{\"address\":" + JSONObject.quote(ip)
      + ",\"port\":" + Integer.parseInt(port.trim()) + ",\"users\":[{\"id\":" + JSONObject.quote(uuid) + ",\"encryption\":\"none\"}]}]},"
      + "\"streamSettings\":{\"network\":\"ws\",\"security\":\"tls\",\"tlsSettings\":{\"serverName\":" + JSONObject.quote(h) + ",\"pinnedPeerCertSha256\":\"" + pin + "\"},"
      + "\"wsSettings\":{\"path\":" + JSONObject.quote(p) + ",\"headers\":{\"Host\":" + JSONObject.quote(hote != null && hote.trim().length() > 0 ? hote.trim() : h) + "}}}},"
      + "{\"tag\":\"direct\",\"protocol\":\"freedom\"},{\"tag\":\"dns-out\",\"protocol\":\"dns\"}],\"routing\":{\"domainStrategy\":\"IPIfNonMatch\",\"rules\":[{\"type\":\"field\",\"inboundTag\":[\"tun\"],\"port\":53,\"outboundTag\":\"dns-out\"}]}}";
  }

  public static String configKcp(String ip, String port, String uuid, String seed, String entete, String chiffrement) {
        dnsttDomaine = null;
    String te = (entete == null) ? "none" : entete.trim();
    if (te.length() == 0) { te = "none"; }
    if (te.equals("wechat-video")) { te = "wechat"; }
    if (!te.matches("none|dns|srtp|utp|wechat|dtls|wireguard")) { throw new IllegalArgumentException("en-tete mKCP inconnu : " + te); }
    String ch = (chiffrement == null) ? "" : chiffrement.trim();
    if (!ch.startsWith("mlkem768x25519plus.")) { throw new IllegalArgumentException("cle de chiffrement VLESS manquante ou invalide"); }
    String sd = (seed == null) ? "" : seed.trim();
    StringBuilder m = new StringBuilder();
    if (sd.length() > 0) { m.append("{\"type\":\"mkcp-legacy\",\"settings\":{\"header\":\"\",\"value\":").append(JSONObject.quote(sd)).append("}}"); }
    if (!te.equals("none")) { if (m.length() > 0) { m.append(","); } m.append("{\"type\":\"mkcp-legacy\",\"settings\":{\"header\":").append(JSONObject.quote(te)).append(",\"value\":\"\"}}"); }
    String fm = (m.length() == 0) ? "" : ",\"finalmask\":{\"udp\":[" + m.toString() + "]}";
    return "{\"log\":{\"loglevel\":\"warning\"},"
      + "\"dns\":{\"servers\":[\"tcp://1.1.1.1\",\"tcp://8.8.8.8\"]},"
      + "\"inbounds\":[{\"tag\":\"tun\",\"protocol\":\"tun\",\"settings\":{\"name\":\"xray0\",\"MTU\":1200},\"sniffing\":{\"enabled\":true,\"destOverride\":[\"http\",\"tls\",\"quic\"]}}],"
      + "\"outbounds\":[{\"tag\":\"proxy\",\"protocol\":\"vless\",\"settings\":{\"vnext\":[{\"address\":" + JSONObject.quote(ip)
      + ",\"port\":" + Integer.parseInt(port.trim()) + ",\"users\":[{\"id\":" + JSONObject.quote(uuid) + ",\"encryption\":" + JSONObject.quote(ch) + "}]}]},"
      + "\"streamSettings\":{\"network\":\"kcp\",\"kcpSettings\":{\"mtu\":1350,\"tti\":20,\"uplinkCapacity\":50,\"downlinkCapacity\":100,\"congestion\":false,\"readBufferSize\":2,\"writeBufferSize\":2}" + fm + "}},"
      + "{\"tag\":\"direct\",\"protocol\":\"freedom\"},{\"tag\":\"dns-out\",\"protocol\":\"dns\"}],\"routing\":{\"domainStrategy\":\"IPIfNonMatch\",\"rules\":[{\"type\":\"field\",\"inboundTag\":[\"tun\"],\"port\":53,\"outboundTag\":\"dns-out\"}]}}";
  }

  public static String configDnstt(Context ctx, String ip, String domaine, String clePublique, String uuid, String chiffrement) {
    String dm = (domaine == null) ? "" : domaine.trim();
    if (dm.length() == 0) { throw new IllegalArgumentException("domaine dnstt manquant (formulaire serveur)"); }
    String cp = (clePublique == null) ? "" : clePublique.trim().toLowerCase();
    if (!cp.matches("[0-9a-f]{64}")) { throw new IllegalArgumentException("cle publique dnstt invalide (64 caracteres hexa attendus)"); }
    String ch = (chiffrement == null) ? "" : chiffrement.trim();
    if (!ch.startsWith("mlkem768x25519plus.")) { throw new IllegalArgumentException("cle de chiffrement VLESS manquante ou invalide"); }
    dnsttIp = ip;
        dnsttDomaine = dm;
        dnsttCle = cp;
    return "{\"log\":{\"loglevel\":\"warning\"},"
      + "\"dns\":{\"servers\":[\"tcp://1.1.1.1\",\"tcp://8.8.8.8\"]},"
      + "\"inbounds\":[{\"tag\":\"tun\",\"protocol\":\"tun\",\"settings\":{\"name\":\"xray0\",\"MTU\":1200},\"sniffing\":{\"enabled\":true,\"destOverride\":[\"http\",\"tls\",\"quic\"]}}],"
      + "\"outbounds\":[{\"tag\":\"proxy\",\"protocol\":\"vless\",\"settings\":{\"vnext\":[{\"address\":\"127.0.0.1\""
      + ",\"port\":" + DNSTT_PORT + ",\"users\":[{\"id\":" + JSONObject.quote(uuid) + ",\"encryption\":" + JSONObject.quote(ch) + "}]}]},"
      + "\"streamSettings\":{\"network\":\"tcp\"}},"
      + "{\"tag\":\"direct\",\"protocol\":\"freedom\"},{\"tag\":\"dns-out\",\"protocol\":\"dns\"}],\"routing\":{\"domainStrategy\":\"IPIfNonMatch\",\"rules\":[{\"type\":\"field\",\"inboundTag\":[\"tun\"],\"port\":53,\"outboundTag\":\"dns-out\"}]}}";
  }

    private static void demarrerDnstt(Context ctx, String ip, String domaine, String clePublique) throws Exception {
        arreterDnstt();
        String bin = ctx.getApplicationInfo().nativeLibraryDir + "/libdnstt.so";
        if (!new java.io.File(bin).exists()) { throw new Exception("libdnstt.so introuvable (apk pas a jour ?)"); }
        java.util.List<String> cmd = new java.util.ArrayList<>();
        cmd.add(bin);
        String dnsAuto = getDnsAuto(ctx);
        if (dnsAuto != null && dnsAuto.length() > 0) {
            cmd.add("-udp"); cmd.add(dnsAuto + ":53");
            jlog("dnstt DNS auto : " + dnsAuto);
        } else {
            cmd.add("-udp"); cmd.add("41.243.0.1:53");
            jlog("dnstt DNS secours : 41.243.0.1");
        }
        cmd.add("-pubkey"); cmd.add(clePublique.trim());
        cmd.add(domaine.trim());
        cmd.add("127.0.0.1:" + DNSTT_PORT);
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.redirectErrorStream(true);
        pb.directory(ctx.getFilesDir());
        dnsttProc = pb.start();
        jlog("dnstt-client demarre (attente session...)");
        final boolean[] pret = {false};
        final Process proc = dnsttProc;
        new Thread(new Runnable() {
            public void run() {
                try (java.io.BufferedReader br = new java.io.BufferedReader(new java.io.InputStreamReader(proc.getInputStream()))) {
                    String line;
                    while ((line = br.readLine()) != null) {
                        jlog("dnstt: " + line);
                        if (line.contains("begin session")) { pret[0] = true; }
                    }
                } catch (Throwable ignored) {}
            }
        }).start();
        for (int i = 0; i < 30 && !pret[0]; i++) { Thread.sleep(200); }
        if (pret[0]) { jlog("dnstt session etablie !"); }
    }

  private static void arreterDnstt() {
    try { if (dnsttProc != null) { dnsttProc.destroy(); } } catch (Throwable e) { }
    dnsttProc = null;
  }

  @Override
  public int onStartCommand(Intent intent, int flags, int startId) {
    if (intent != null && "STOP".equals(intent.getAction())) { arreter(); return START_NOT_STICKY; }
    final String cfg = intent == null ? null : intent.getStringExtra("config");
    if (cfg == null) { etat = "erreur:config vide"; return START_NOT_STICKY; }
    etat = "connexion"; premierPlan(); jlog("Demarrage du VPN"); cfgSave = cfg; if (netCb == null) { surveillerReseau(); }
    new Thread(new Runnable() {
      public void run() { demarrer(cfg); }
    }).start();
    return START_NOT_STICKY;
  }

  private void demarrer(String cfgIn) {
    try {
      String cfg = cfgIn;
      Builder b = new Builder();
      b.setSession("ExauchVPN").addAddress("172.19.0.1", 30).addRoute("0.0.0.0", 0)
       .addDnsServer("1.1.1.1").addDnsServer("8.8.8.8").setMtu(1200);
      try { b.addDisallowedApplication(getPackageName()); jlog("addDisallowedApplication OK pour " + getPackageName()); } catch (Throwable e) { jlog("addDisallowedApplication ECHEC: " + e); }
      tun = b.establish();
      if (tun == null) { throw new Exception("TUN refuse"); }
            if (dnsttDomaine != null) {
                demarrerDnstt(this, dnsttIp, dnsttDomaine, dnsttCle);
            }
      Libv2ray.initCoreEnv(getFilesDir().getAbsolutePath(), "");
      ctrl = Libv2ray.newCoreController(new CoreCallbackHandler() {
        public long onEmitStatus(long a, String s) { return 0; }
        public long shutdown() { return 0; }
        public long startup() { return 0; }
      });
      ctrl.startLoop(cfg, tun.getFd()); try { int u = android.os.Process.myUid(); baseTx = Math.max(0, android.net.TrafficStats.getUidTxBytes(u)); baseRx = Math.max(0, android.net.TrafficStats.getUidRxBytes(u)); } catch (Throwable e) { baseTx = 0; baseRx = 0; }
      debut = System.currentTimeMillis();
      etat = "connexion"; final Object cc = ctrl; new Thread(new Runnable() { public void run() { String r = "erreur:serveur injoignable (verifie chemin, SNI, certificat)"; for (int i = 0; i < 3; i++) { try { if (ctrl != cc) { return; } String testUrl = (dnsttProc != null) ? "http://gstatic.com" : "https://gstatic.com"; long d = ctrl.measureDelay(testUrl); if (d >= 0) { r = null; break; } } catch (Throwable e) { r = "erreur:" + String.valueOf(e.getMessage()); } try { Thread.sleep(1500); } catch (Throwable e) { } } if (ctrl != cc) { return; } if (r == null) { debut = System.currentTimeMillis(); etat = "connecte"; jlog("Connecte : test serveur OK"); } else if (dnsttProc != null) { nettoyer(); etat = "erreur:tunnel DNS sans reponse du serveur"; jlog("Echec : le DNS operateur ne repond pas"); } else { nettoyer(); etat = r; jlog(r); } } }).start();
    } catch (Throwable e) {
      nettoyer();
      etat = "erreur:" + String.valueOf(e.getMessage()); jlog("Erreur : " + String.valueOf(e.getMessage()));
    }
  }

  private void premierPlan() {
    try {
      android.app.NotificationManager nm = (android.app.NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
      android.app.Notification.Builder nb;
      if (Build.VERSION.SDK_INT >= 26) {
        if (nm != null && nm.getNotificationChannel(CANAL) == null) {
          android.app.NotificationChannel ch = new android.app.NotificationChannel(CANAL, "ExauchVPN", android.app.NotificationManager.IMPORTANCE_LOW);
          nm.createNotificationChannel(ch);
        }
        nb = new android.app.Notification.Builder(this, CANAL);
      } else {
        nb = new android.app.Notification.Builder(this);
      }
      int fl = android.app.PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? android.app.PendingIntent.FLAG_IMMUTABLE : 0);
      Intent li = getPackageManager().getLaunchIntentForPackage(getPackageName());
      if (li != null) { nb.setContentIntent(android.app.PendingIntent.getActivity(this, 0, li, fl)); }
      Intent st = new Intent(this, XrayService.class).setAction("STOP");
      nb.addAction(android.R.drawable.ic_menu_close_clear_cancel, "Deconnecter", android.app.PendingIntent.getService(this, 1, st, fl));
      nb.setContentTitle("ExauchVPN").setContentText("VPN actif").setSmallIcon(android.R.drawable.ic_lock_lock).setOngoing(true);
      android.app.Notification n = nb.build();
      if (Build.VERSION.SDK_INT >= 34) {
        startForeground(7711, n, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED);
      } else {
        startForeground(7711, n);
      }
    } catch (Throwable e) {
      jlog("Notification : " + String.valueOf(e.getMessage()));
    }
  }

  private void retirerPremierPlan() {
    try { stopForeground(true); } catch (Throwable e) { }
  }

  private void nettoyer() {
    try { if (ctrl != null) { ctrl.stopLoop(); } } catch (Throwable e) { }
    try { if (tun != null) { tun.close(); } } catch (Throwable e) { }
    arreterDnstt();
    ctrl = null; tun = null; debut = 0;
  }

  private void arreter() {
    nettoyer(); arreterReseau();
    etat = "deconnecte"; jlog("Deconnecte"); retirerPremierPlan();
    stopSelf();
  }

  @Override
  public void onDestroy() { nettoyer(); arreterReseau(); etat = "deconnecte"; super.onDestroy(); }

    private static String getDnsAuto(Context ctx) {
        try {
            ConnectivityManager c = (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (c != null) {
                Network[] nets = c.getAllNetworks();
                String fallbackIp = null;
                if (nets != null) {
                    for (Network n : nets) {
                        android.net.NetworkCapabilities nc = c.getNetworkCapabilities(n);
                        if (nc == null || nc.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN)) continue;
                        android.net.LinkProperties lp = c.getLinkProperties(n);
                        if (lp != null && lp.getDnsServers() != null) {
                            for (java.net.InetAddress a : lp.getDnsServers()) {
                                String ip = a.getHostAddress();
                                jlog("Inspect DNS net: " + ip + " (cell=" + nc.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR) + ")");
                                if (ip == null || ip.contains(":") || ip.startsWith("127.") || ip.equals("172.19.0.1")) continue;
                                if (nc.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR)) {
                                    if (ip.equals("8.8.8.8") || ip.equals("8.8.4.4") || ip.equals("1.1.1.1")) continue;
                                    jlog("DNS operateur (cellulaire) trouve : " + ip);
                                    return ip;
                                }
                                if (fallbackIp == null) fallbackIp = ip;
                            }
                        }
                    }
                }
                if (fallbackIp != null) return fallbackIp;
            }
        } catch (Throwable ignored) {}
        return null;
    }
}
