// Copyright 2026 The Bone Authors
// Use of this source code is governed by the MIT license that can be found in
// the LICENSE file.

package org.chromium.bone.qr;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.net.Uri;
import android.net.wifi.WifiNetworkSuggestion;
import android.provider.ContactsContract;
import android.provider.Settings;
import android.text.TextUtils;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.chromium.base.Log;
import org.chromium.bone.ui.BoneFormatters;
import org.chromium.bone.ui.BoneIconDrawable.Glyph;
import org.chromium.bone.ui.BoneSheetHost;
import org.chromium.bone.ui.BoneTheme;
import org.chromium.bone.ui.BoneUiKit;
import org.chromium.build.annotations.NullMarked;
import org.chromium.build.annotations.Nullable;
import org.chromium.chrome.browser.tab.Tab;
import org.chromium.components.embedder_support.util.UrlUtilities;
import org.chromium.url.GURL;

import java.util.ArrayList;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Floating dark result card for scanned QR payloads (URLs, Wi-Fi, contacts, intents, text). */
@NullMarked
public final class BoneQrSheet {
    private static final String TAG = "BoneQrSheet";
    private static final Set<String> DISALLOWED_SCHEMES = Set.of(
            "javascript", "data", "file", "content", "chrome", "chrome-native",
            "chrome-untrusted", "about", "blob", "view-source", "filesystem", "intent", "android-app");
    private static final Pattern WIFI_FIELD = Pattern.compile("([SPTH]):((?:\\\\.|[^;])*)");

    public interface Host {
        void openUrl(String url, boolean newTab);
        void openSearch(String query);
        void copyUrl(GURL url);
        void copyText(String label, String text, boolean sensitive);
        void rescan();
    }

    private final BoneSheetHost mHost;

    public static @Nullable BoneQrSheet show(
            Activity activity, String rawText, @Nullable Tab currentTab, boolean isEmptyState, Host host) {
        if (activity.isFinishing() || activity.isDestroyed()) return null;
        String text = rawText.trim();
        if (text.isEmpty()) return null;
        BoneQrSheet sheet = new BoneQrSheet(activity, text, currentTab != null && !isEmptyState, host);
        sheet.mHost.show();
        return sheet;
    }

    public void dismiss() { mHost.dismissImmediate(); }

    @SuppressLint("SetTextI18n")
    private BoneQrSheet(Activity a, String raw, boolean hasLiveTab, Host host) {
        BoneTheme t = BoneTheme.of(a, true, false);
        mHost = new BoneSheetHost(a, t, false, true, true, new BoneSheetHost.Delegate() {});

        LinearLayout body = BoneUiKit.col(a);
        body.setPadding(t.dp(18), t.dp(4), t.dp(18), t.dp(18));

        String badge = "Text";
        int badgeBg = 0x18FFFFFF, badgeInk = 0xFFD4D4DC;
        String headline = raw, detail = null;
        String priLabel = "Search Brave", secLabel = "Copy text";
        Runnable onPri = () -> host.openSearch(raw), onSec = () -> host.copyText("Text", raw, false);

        String lower = raw.toLowerCase(Locale.ROOT);
        if (lower.startsWith("wifi:")) {
            badge = "Wi-Fi";
            String ssid = "", pass = "", sec = "";
            boolean hidden = false;
            Matcher m = WIFI_FIELD.matcher(raw.substring(5));
            while (m.find()) {
                String k = m.group(1), v = unescape(m.group(2));
                if ("S".equals(k)) ssid = v;
                else if ("P".equals(k)) pass = v;
                else if ("T".equals(k)) sec = v.toUpperCase(Locale.ROOT);
                else if ("H".equals(k)) hidden = "true".equalsIgnoreCase(v);
            }
            String fSsid = ssid, fPass = pass, fSec = sec;
            boolean fHidden = hidden;
            headline = ssid.isEmpty() ? "Wi-Fi network" : ssid;
            detail = (sec.isEmpty() ? "Open" : sec) + (pass.isEmpty() ? "" : " · Password hidden");
            priLabel = "Connect";
            onPri = () -> launchWifiAdd(a, fSsid, fPass, fSec, fHidden);
            secLabel = pass.isEmpty() ? "Copy name" : "Copy password";
            onSec = () -> host.copyText(fPass.isEmpty() ? "Network" : "Password", fPass.isEmpty() ? fSsid : fPass, !fPass.isEmpty());
        } else if (lower.startsWith("begin:vcard") || lower.startsWith("mecard:")) {
            badge = "Contact";
            String[] c = parseContact(raw); // [name, phone, email, org]
            headline = !c[0].isEmpty() ? c[0] : (!c[1].isEmpty() ? c[1] : (!c[2].isEmpty() ? c[2] : "Contact"));
            detail = joinNonEmpty(" · ", c[3], c[1], c[2]);
            priLabel = "Save contact";
            onPri = () -> launchContactAdd(a, c[0], c[1], c[2], c[3]);
            String copyVal = !c[1].isEmpty() ? c[1] : (!c[2].isEmpty() ? c[2] : raw);
            secLabel = !c[1].isEmpty() ? "Copy phone" : "Copy";
            onSec = () -> host.copyText("Contact", copyVal, false);
        } else {
            GURL gurl = new GURL(raw);
            if (gurl.isValid() && UrlUtilities.isHttpOrHttps(gurl)) {
                boolean http = "http".equals(gurl.getScheme());
                badge = http ? "Not secure · HTTP" : "Link";
                if (http) { badgeBg = 0x28FBBF24; badgeInk = 0xFFFBBF24; }
                headline = BoneFormatters.stripWww(gurl.getHost());
                if (headline.isEmpty()) headline = gurl.getSpec();
                detail = gurl.getSpec();
                priLabel = hasLiveTab ? "Open in new tab" : "Open";
                onPri = () -> host.openUrl(gurl.getSpec(), true);
                secLabel = hasLiveTab ? "Open here" : "Copy link";
                onSec = hasLiveTab ? () -> host.openUrl(gurl.getSpec(), false) : () -> host.copyUrl(gurl);
            } else {
                int colon = raw.indexOf(':');
                String scheme = colon > 0 ? lower.substring(0, colon) : "";
                if (colon > 0 && !raw.contains(" ") && !DISALLOWED_SCHEMES.contains(scheme)) {
                    Intent intent = buildExternalIntent(a, scheme, raw);
                    if (intent != null) {
                        badge = scheme.toUpperCase(Locale.ROOT);
                        headline = raw.substring(colon + 1);
                        if (headline.isEmpty()) headline = raw;
                        priLabel = "Open";
                        onPri = () -> { try { a.startActivity(intent); } catch (RuntimeException e) { Log.w(TAG, "Launch failed", e); } };
                        secLabel = "Copy";
                        String fBadge = badge;
                        onSec = () -> host.copyText(fBadge, raw, false);
                    }
                }
            }
        }

        // Top row: badge + rescan + close
        LinearLayout top = BoneUiKit.row(a, Gravity.CENTER_VERTICAL);
        TextView badgeTv = BoneUiKit.singleLine(a, badge, 11.5f, badgeInk, BoneTheme.TYPE_MEDIUM_BOLD);
        badgeTv.setPadding(t.dp(10), t.dp(4), t.dp(10), t.dp(4));
        badgeTv.setBackground(BoneUiKit.roundedRect(badgeBg, 0, 0, t.dp(999)));
        top.addView(badgeTv, BoneUiKit.lp(-2, -2));
        top.addView(new android.view.View(a), BoneUiKit.lpWeight(0, 1, 1f));
        top.addView(BoneUiKit.iconButton(a, t, Glyph.QR, 34, 16f, 1.8f, t.surfaceBg, t.ink, "Scan again",
                () -> mHost.dismissAnimated(host::rescan)));
        android.widget.ImageView closeBtn = BoneUiKit.iconButton(a, t, Glyph.CLOSE, 34, 15f, 1.85f, t.surfaceBg, t.subInk, "Close",
                () -> mHost.dismissAnimated(null));
        ((LinearLayout.LayoutParams) closeBtn.getLayoutParams()).setMarginStart(t.dp(8));
        top.addView(closeBtn);
        body.addView(top, BoneUiKit.lp(-1, -2));

        TextView headTv = BoneUiKit.text(a, headline, 18f, t.ink, BoneTheme.TYPE_MEDIUM_BOLD);
        headTv.setMaxLines(2);
        headTv.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams hLp = BoneUiKit.lp(-1, -2);
        hLp.topMargin = t.dp(12);
        body.addView(headTv, hLp);

        if (detail != null && !detail.isEmpty() && !detail.equals(headline)) {
            TextView detTv = BoneUiKit.text(a, detail, 13f, t.subInk, BoneTheme.TYPE_REGULAR);
            detTv.setMaxLines(4);
            detTv.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams dLp = BoneUiKit.lp(-1, -2);
            dLp.topMargin = t.dp(4);
            body.addView(detTv, dLp);
        }

        LinearLayout actions = BoneUiKit.row(a, Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams aLp = BoneUiKit.lp(-1, -2);
        aLp.topMargin = t.dp(18);
        Runnable fPri = onPri, fSec = onSec;
        TextView secBtn = makeButton(a, t, secLabel, t.surfaceBg, t.ink, () -> mHost.dismissAnimated(fSec));
        LinearLayout.LayoutParams sLp = BoneUiKit.lpWeight(0, t.dp(44), 1f);
        sLp.setMarginEnd(t.dp(10));
        actions.addView(secBtn, sLp);
        actions.addView(makeButton(a, t, priLabel, 0xFFF4F4F7, 0xFF141418, () -> mHost.dismissAnimated(fPri)),
                BoneUiKit.lpWeight(0, t.dp(44), 1f));
        body.addView(actions, aLp);

        mHost.sheetContainer().addView(body, BoneUiKit.lp(-1, -2));
    }

    private static TextView makeButton(Activity a, BoneTheme t, String label, int bg, int ink, Runnable onClick) {
        TextView tv = BoneUiKit.singleLine(a, label, 14.5f, ink, BoneTheme.TYPE_MEDIUM_BOLD);
        tv.setGravity(Gravity.CENTER);
        tv.setPaddingRelative(t.dp(12), 0, t.dp(12), 0);
        int ripple = BoneTheme.isDarkColor(bg) ? t.ripple : 0x1F000000;
        int border = BoneTheme.isDarkColor(bg) ? t.surfaceBorder : 0x18000000;
        tv.setBackground(BoneUiKit.ripple(bg, border, t.hairlinePx(), t.dp(14), ripple));
        tv.setClickable(true);
        tv.setFocusable(true);
        tv.setOnClickListener(v -> { BoneUiKit.hapticTick(v); onClick.run(); });
        return tv;
    }

    private static @Nullable Intent buildExternalIntent(Activity a, String scheme, String raw) {
        Uri uri = Uri.parse(raw);
        Intent intent = switch (scheme) {
            case "tel" -> new Intent(Intent.ACTION_DIAL, uri);
            case "mailto", "sms", "smsto" -> new Intent(Intent.ACTION_SENDTO, uri);
            default -> new Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE);
        };
        ResolveInfo ri = a.getPackageManager().resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY);
        return (ri != null && ri.activityInfo != null && !a.getPackageName().equals(ri.activityInfo.packageName))
                ? intent : null;
    }

    private static void launchWifiAdd(Activity a, String ssid, String pass, String sec, boolean hidden) {
        if (ssid.isEmpty()) return;
        WifiNetworkSuggestion.Builder b = new WifiNetworkSuggestion.Builder().setSsid(ssid).setIsHiddenSsid(hidden);
        if (!pass.isEmpty()) {
            if (sec.contains("SAE") || sec.contains("WPA3")) b.setWpa3Passphrase(pass);
            else b.setWpa2Passphrase(pass);
        }
        ArrayList<WifiNetworkSuggestion> list = new ArrayList<>();
        list.add(b.build());
        Intent i = new Intent(Settings.ACTION_WIFI_ADD_NETWORKS).putParcelableArrayListExtra(Settings.EXTRA_WIFI_NETWORK_LIST, list);
        try { a.startActivity(i); } catch (RuntimeException e) { Log.w(TAG, "Wi-Fi add failed", e); }
    }

    private static void launchContactAdd(Activity a, String name, String phone, String email, String org) {
        Intent i = new Intent(ContactsContract.Intents.Insert.ACTION).setType(ContactsContract.RawContacts.CONTENT_TYPE);
        if (!name.isEmpty()) i.putExtra(ContactsContract.Intents.Insert.NAME, name);
        if (!phone.isEmpty()) i.putExtra(ContactsContract.Intents.Insert.PHONE, phone);
        if (!email.isEmpty()) i.putExtra(ContactsContract.Intents.Insert.EMAIL, email);
        if (!org.isEmpty()) i.putExtra(ContactsContract.Intents.Insert.COMPANY, org);
        try { a.startActivity(i); } catch (RuntimeException e) { Log.w(TAG, "Contact add failed", e); }
    }

    private static String[] parseContact(String raw) {
        String name = "", phone = "", email = "", org = "";
        boolean mecard = raw.toLowerCase(Locale.ROOT).startsWith("mecard:");
        String[] parts = mecard ? raw.substring(7).split(";") : raw.split("\\r?\\n");
        for (String line : parts) {
            int c = line.indexOf(':');
            if (c <= 0) continue;
            String k = line.substring(0, c).toUpperCase(Locale.ROOT).split(";")[0];
            String v = unescape(line.substring(c + 1).trim());
            if (v.isEmpty()) continue;
            if (("FN".equals(k) || "N".equals(k)) && name.isEmpty()) name = v.replace(';', ' ').trim();
            else if ("TEL".equals(k) && phone.isEmpty()) phone = v;
            else if ("EMAIL".equals(k) && email.isEmpty()) email = v;
            else if ("ORG".equals(k) && org.isEmpty()) org = v;
        }
        return new String[] {name, phone, email, org};
    }

    private static String unescape(@Nullable String s) {
        return s == null ? "" : s.replaceAll("\\\\([\\\\;:,\"])", "$1");
    }

    private static String joinNonEmpty(String sep, String... parts) {
        StringBuilder sb = new StringBuilder();
        for (String p : parts) {
            if (p != null && !p.isEmpty()) {
                if (sb.length() > 0) sb.append(sep);
                sb.append(p);
            }
        }
        return sb.toString();
    }
}
