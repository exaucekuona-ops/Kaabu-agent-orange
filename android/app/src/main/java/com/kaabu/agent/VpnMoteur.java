package com.kaabu.agent;

import android.content.Context;

public class VpnMoteur {
  private static volatile String etat = "deconnecte";
  private static volatile boolean xray = false;
  private static Context appCtx = null;

  public static String etat() { if (xray) { return XrayService.etat(); } return etat; }

  public static long duree() { if (xray) { return XrayService.duree(); } return 0; }

  public static String octets() { if (xray) { return XrayService.octets(); } return "0,0"; }
  public static String journal() { return XrayService.journal(); }

  public static void demarrer(final Context ctx, final String texte) {
    appCtx = ctx.getApplicationContext();
    if (texte == null || !texte.startsWith("dnstt|")) {
      xray = false;
      etat = "erreur:config dnstt invalide";
      return;
    }
    try {
      String[] k = texte.split("\\|", -1);
      // dnstt|ip|port|uuid|seed|entete|chiffrement|domaine|clepublique
      if (k.length < 9 || k[7].trim().isEmpty() || k[8].trim().isEmpty()) { xray = false; etat = "erreur:config dnstt incomplete (domaine ou cle publique manquant)"; return; }
      if (k[6].trim().isEmpty()) { xray = false; etat = "erreur:cle de chiffrement VLESS manquante (formulaire serveur)"; return; }
      String cfgD = XrayService.configDnstt(appCtx, k[1], k[7].trim(), k[8].trim(), k[3], k[6].trim());
      xray = true;
      appCtx.startService(new android.content.Intent(appCtx, XrayService.class).putExtra("config", cfgD));
    } catch (Throwable e) {
      xray = false;
      etat = "erreur:" + String.valueOf(e.getMessage());
    }
  }

  public static void arreter() {
    if (xray) {
      xray = false;
      try { appCtx.startService(new android.content.Intent(appCtx, XrayService.class).setAction("STOP")); } catch (Throwable e) { }
    }
    etat = "deconnecte";
  }
}
