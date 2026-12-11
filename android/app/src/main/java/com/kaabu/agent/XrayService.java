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
import com.trilead.ssh2.Connection;
import com.trilead.ssh2.DynamicPortForwarder;

public class XrayService extends VpnService {
  private static volatile String etat = "deconnecte";
  private static volatile long debut = 0;
  private CoreController ctrl = null;
  private ParcelFileDescriptor tun = null;
  private Connection ssh = null;
  private DynamicPortForwarder dpf = null;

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
  private String sshSave = null;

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
              try { nettoyer(); etat = "connexion"; demarrer(cfgSave, sshSave); } finally { relance = false; }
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
  public static String octets() { return "0,0"; }

  public static String config(String ip, String port, String uuid, String sni, String chemin) {
    String h = sni.length() > 0 ? sni : ip;
    String p = chemin == null ? "" : chemin.trim(); if (p.length() == 0) { throw new IllegalArgumentException("Chemin WebSocket vide : remplis le champ Chemin du VPN (ex: /vpnjantit)"); } if (!p.startsWith("/")) { p = "/" + p; }
    return "{\"log\":{\"loglevel\":\"warning\"},"
      + "\"dns\":{\"servers\":[\"1.1.1.1\",\"8.8.8.8\"]},"
      + "\"inbounds\":[{\"tag\":\"tun\",\"protocol\":\"tun\",\"settings\":{\"name\":\"xray0\",\"MTU\":1500}}],"
      + "\"outbounds\":[{\"tag\":\"proxy\",\"protocol\":\"vless\",\"settings\":{\"vnext\":[{\"address\":" + JSONObject.quote(ip)
      + ",\"port\":" + Integer.parseInt(port.trim()) + ",\"users\":[{\"id\":" + JSONObject.quote(uuid) + ",\"encryption\":\"none\"}]}]},"
      + "\"streamSettings\":{\"network\":\"ws\",\"security\":\"tls\",\"tlsSettings\":{\"serverName\":" + JSONObject.quote(h) + ",\"pinnedPeerCertSha256\":\"c71509e8a9f5009b79463792558c440eaf708a988a749a7a6620fae88c982143\"},"
      + "\"wsSettings\":{\"path\":" + JSONObject.quote(p) + ",\"headers\":{\"Host\":" + JSONObject.quote(h) + "}}}},"
      + "{\"tag\":\"direct\",\"protocol\":\"freedom\"}]}";
  }

  public static String configSsh(int portLocal) {
    return "{\"log\":{\"loglevel\":\"warning\"},"
      + "\"dns\":{\"servers\":[\"tcp://1.1.1.1\",\"tcp://8.8.8.8\"]},"
      + "\"inbounds\":[{\"tag\":\"tun\",\"protocol\":\"tun\",\"settings\":{\"name\":\"xray0\",\"MTU\":1500}}],"
      + "\"outbounds\":[{\"tag\":\"proxy\",\"protocol\":\"socks\",\"settings\":{\"servers\":[{\"address\":\"127.0.0.1\",\"port\":" + portLocal + "}]}},"
      + "{\"tag\":\"direct\",\"protocol\":\"freedom\"}]}";
  }

  @Override
  public int onStartCommand(Intent intent, int flags, int startId) {
    if (intent != null && "STOP".equals(intent.getAction())) { arreter(); return START_NOT_STICKY; }
    final String cfg = intent == null ? null : intent.getStringExtra("config");
    final String sshInfo = intent == null ? null : intent.getStringExtra("ssh");
    if (cfg == null && sshInfo == null) { etat = "erreur:config vide"; return START_NOT_STICKY; }
    etat = "connexion"; jlog("Demarrage du VPN"); cfgSave = cfg; sshSave = sshInfo; if (netCb == null) { surveillerReseau(); }
    new Thread(new Runnable() {
      public void run() { demarrer(cfg, sshInfo); }
    }).start();
    return START_NOT_STICKY;
  }

  private void demarrer(String cfgIn, String sshInfo) {
    try {
      String cfg = cfgIn;
      if (sshInfo != null) {
        String[] a = sshInfo.split("\\|", 4);
        ssh = new Connection(a[0], Integer.parseInt(a[1].trim()));
        ssh.connect(null, 15000, 15000);
        if (!ssh.authenticateWithPassword(a[2], a[3])) { throw new Exception("SSH: nom ou mot de passe refuse"); }
        dpf = ssh.createDynamicPortForwarder(10809);
        cfg = configSsh(10809);
      }
      Builder b = new Builder();
      b.setSession("ExauchVPN").addAddress("172.19.0.1", 30).addRoute("0.0.0.0", 0)
       .addDnsServer("1.1.1.1").addDnsServer("8.8.8.8").setMtu(1500);
      try { b.addDisallowedApplication(getPackageName()); } catch (Throwable e) { }
      tun = b.establish();
      if (tun == null) { throw new Exception("TUN refuse"); }
      Libv2ray.initCoreEnv(getFilesDir().getAbsolutePath(), "");
      ctrl = Libv2ray.newCoreController(new CoreCallbackHandler() {
        public long onEmitStatus(long a, String s) { return 0; }
        public long shutdown() { return 0; }
        public long startup() { return 0; }
      });
      ctrl.startLoop(cfg, tun.getFd());
      debut = System.currentTimeMillis();
      etat = "connexion"; final Object cc = ctrl; new Thread(new Runnable() { public void run() { String r = "erreur:serveur injoignable (verifie chemin, SNI, certificat)"; for (int i = 0; i < 3; i++) { try { if (ctrl != cc) { return; } long d = ctrl.measureDelay("https://www.gstatic.com/generate_204"); if (d >= 0) { r = null; break; } } catch (Throwable e) { r = "erreur:" + String.valueOf(e.getMessage()); } try { Thread.sleep(1500); } catch (Throwable e) { } } if (ctrl != cc) { return; } if (r == null) { debut = System.currentTimeMillis(); etat = "connecte"; jlog("Connecte : test serveur OK"); } else { nettoyer(); etat = r; jlog(r); } } }).start();
    } catch (Throwable e) {
      nettoyer();
      etat = "erreur:" + String.valueOf(e.getMessage()); jlog("Erreur : " + String.valueOf(e.getMessage()));
    }
  }

  private void nettoyer() {
    try { if (dpf != null) { dpf.close(); } } catch (Throwable e) { }
    try { if (ssh != null) { ssh.close(); } } catch (Throwable e) { }
    dpf = null; ssh = null;
    try { if (ctrl != null) { ctrl.stopLoop(); } } catch (Throwable e) { }
    try { if (tun != null) { tun.close(); } } catch (Throwable e) { }
    ctrl = null; tun = null; debut = 0;
  }

  private void arreter() {
    nettoyer(); arreterReseau();
    etat = "deconnecte"; jlog("Deconnecte");
    stopSelf();
  }

  @Override
  public void onDestroy() { nettoyer(); arreterReseau(); etat = "deconnecte"; super.onDestroy(); }
}
