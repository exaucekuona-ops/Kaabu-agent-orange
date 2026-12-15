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
    if (texte != null && texte.startsWith("dnstt|")) {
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
      return;
    }
    if (texte != null && texte.startsWith("kcp|")) {
      try {
        String[] k = texte.split("\\|", -1);
        if (k.length < 7 || k[6].trim().isEmpty()) { xray = false; etat = "erreur:cle de chiffrement VLESS manquante (formulaire serveur)"; return; }
        String cfgK = XrayService.configKcp(k[1], k[2], k[3], k[4].trim(), k[5], k[6].trim());
        xray = true;
        appCtx.startService(new android.content.Intent(appCtx, XrayService.class).putExtra("config", cfgK));
      } catch (Throwable e) {
        xray = false;
        etat = "erreur:" + String.valueOf(e.getMessage());
      }
      return;
    }
    if (texte == null || !texte.startsWith("xray|")) {
      xray = false;
      etat = "erreur:config xray invalide";
      return;
    }
    try {
      String[] a = texte.split("\\|", -1);
      String cfg = XrayService.config(a[1], a[2], a[3], a[4], a[5], a.length > 6 ? a[6] : "", a.length > 7 ? a[7] : "");
      xray = true;
      appCtx.startService(new android.content.Intent(appCtx, XrayService.class).putExtra("config", cfg));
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
