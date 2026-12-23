package io.github.abdurazaaqmohammed.ui.common.util;

import android.app.Activity;
import androidx.appcompat.app.AlertDialog;

import io.github.abdurazaaqmohammed.ui.common.base.BaseDialog;
import android.content.*;
import android.widget.TextView;
import android.widget.Button;
import android.widget.LinearLayout;
import android.view.View;
import android.widget.ScrollView;
import android.widget.Toast;
import java.io.*;
import java.util.*;
import java.util.regex.*;

/** Bilingual (Hebrew + English) error dialog. */
public final class Bilingual {
    private static List<String[]> table;                 // {english, hebrew}
    private static final Map<String,String[]> exact = new HashMap<String,String[]>();
    private static final List<Object[]> templates = new ArrayList<Object[]>(); // {Pattern, pair, side}
    private static final Pattern ARG = Pattern.compile("%(\\d+\\$)?[sd]");

    /** Hebrew text of a message. Returns the message if the locale is not Hebrew. */
    public static CharSequence hebrew(Context c, CharSequence message) {
        if (message == null) return null;
        String language = c.getResources().getConfiguration().getLocales().get(0).getLanguage();
        if (!"iw".equals(language) && !"he".equals(language)) return message;
        load(c);
        return pair(message.toString())[1];
    }

    private static synchronized void load(Context c) {
        if (table != null) return;
        table = new ArrayList<String[]>();
        try {
            BufferedReader r = new BufferedReader(new InputStreamReader(c.getAssets().open("bi.tsv"), "UTF-8"));
            for (String l; (l = r.readLine()) != null; ) {
                int t = l.indexOf('\t');
                if (t < 1) continue;
                String[] p = { l.substring(0, t).trim(), l.substring(t + 1).trim() };
                if (p[0].length() == 0 || p[1].length() == 0 || p[0].equals(p[1])) continue;
                table.add(p);
                for (int s = 0; s < 2; s++) {
                    if (!exact.containsKey(p[s])) exact.put(p[s], p);
                    if (ARG.matcher(p[s]).find() && ARG.matcher(p[s]).replaceAll("").trim().length() >= 5) {
                        StringBuilder re = new StringBuilder();
                        Matcher m = ARG.matcher(p[s]);
                        int last = 0;
                        while (m.find()) {
                            re.append(Pattern.quote(p[s].substring(last, m.start()))).append("(.*?)");
                            last = m.end();
                        }
                        re.append(Pattern.quote(p[s].substring(last)));
                        templates.add(new Object[] { Pattern.compile(re.toString()), p, s });
                    }
                }
            }
            r.close();
        } catch (IOException ignored) { }
    }

    private static String fill(String target, Matcher m) {
        Matcher a = ARG.matcher(target);
        StringBuffer out = new StringBuffer();
        int next = 1;
        while (a.find()) {
            int i = a.group(1) != null ? Integer.parseInt(a.group(1).substring(0, a.group(1).length() - 1)) : next++;
            a.appendReplacement(out, Matcher.quoteReplacement(i <= m.groupCount() ? m.group(i) : ""));
        }
        a.appendTail(out);
        return out.toString();
    }

    /** Returns {english, hebrew} for one line. */
    private static String[] pair(String line) {
        String t = line.trim();
        if (t.length() == 0 || t.startsWith("at ") || t.startsWith("...") || t.startsWith("Caused by") || t.contains("Exception:")) return new String[] { line, line };
        String[] p = exact.get(t);
        if (p != null) return p;
        for (Object[] x : templates) {
            Matcher m = ((Pattern) x[0]).matcher(t);
            if (m.matches()) {
                String[] q = (String[]) x[1];
                int s = (Integer) x[2];
                String other = fill(q[1 - s], m);
                return s == 0 ? new String[] { t, other } : new String[] { other, t };
            }
        }
        String[] best = null;
        int side = 0, len = 0;
        for (String[] q : table) {
            for (int s = 0; s < 2; s++) {
                if (q[s].length() > len && q[s].length() >= 8 && t.indexOf(q[s]) >= 0) {
                    best = q; side = s; len = q[s].length();
                }
            }
        }
        if (best == null) return new String[] { line, line };
        String other = t.replace(best[side], best[1 - side]);
        return side == 0 ? new String[] { t, other } : new String[] { other, t };
    }

    private static String build(List<String[]> rows, int lang, boolean alternate) {
        // lang: 0 = English, 1 = Hebrew, 2 = both
        StringBuilder b = new StringBuilder();
        if (lang < 2) {
            for (String[] r : rows) b.append(r[lang]).append('\n');
        } else if (alternate) {
            for (String[] r : rows) {
                if (!r[0].equals(r[1])) b.append('\u200F').append(r[1]).append('\n').append('\u200E').append(r[0]).append('\n');
                else b.append(r[0]).append('\n');
            }
        } else {
            for (int s = 1; s >= 0; s--) {
                for (String[] r : rows) if (!r[0].equals(r[1])) b.append(s == 1 ? '\u200F' : '\u200E').append(r[s]).append('\n');
                b.append('\n');
            }
            for (String[] r : rows) if (r[0].equals(r[1]) && r[0].trim().length() > 0) b.append(r[0]).append('\n');
        }
        return b.toString().trim();
    }

    public static void show(final Activity a, final int titleRes, final String msg) {
        a.runOnUiThread(new Runnable() {
            public void run() {
                if (a.isFinishing() || a.isDestroyed()) return;
                load(a);
                String[] title = pair(a.getString(titleRes));
                List<String[]> rows = new ArrayList<String[]>();
                for (String l : String.valueOf(msg).split("\n", -1)) rows.add(pair(l));
                dialog(a, title, rows);
            }
        });
    }

    private static void dialog(final Activity a, final String[] title, final List<String[]> rows) {
        final SharedPreferences prefs = a.getSharedPreferences("mpbi", 0);
        final boolean alt = prefs.getBoolean("alternate", false);
        TextView tv = new TextView(a);
        tv.setText(build(rows, 2, alt));
        tv.setTextIsSelectable(true);
        tv.setTextSize(13);
        int pad = (int) (16 * a.getResources().getDisplayMetrics().density);
        tv.setPadding(pad, pad / 2, pad, pad / 2);
        ScrollView sv = new ScrollView(a);
        sv.addView(tv);

        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.addView(sv, new LinearLayout.LayoutParams(-1, 0, 1f));
        LinearLayout bar = new LinearLayout(a);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        box.addView(bar, new LinearLayout.LayoutParams(-1, -2));

        final AlertDialog d = BaseDialog.builder(a)
            .setTitle(title[0].equals(title[1]) ? title[0] : title[1] + " / " + title[0])
            .setView(box)
            .create();
        button(a, bar, "העתקה", new View.OnClickListener() {
            public void onClick(View v) { copy(a, rows, alt); }   // the error stays open
        });
        button(a, bar, alt ? "בלוקים" : "לסירוגין", new View.OnClickListener() {
            public void onClick(View v) {
                prefs.edit().putBoolean("alternate", !alt).apply();
                d.dismiss();
                dialog(a, title, rows);
            }
        });
        button(a, bar, "סגירה", new View.OnClickListener() {
            public void onClick(View v) { d.dismiss(); }
        });
        d.show();
        AppFont.applyTo(tv);
    }

    private static void button(Activity a, LinearLayout bar, String text, View.OnClickListener click) {
        Button b = new Button(a, null, android.R.attr.borderlessButtonStyle);
        b.setText(text);
        b.setTextSize(13);
        b.setSingleLine(true);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setPadding(0, 0, 0, 0);
        b.setOnClickListener(click);
        bar.addView(b, new LinearLayout.LayoutParams(0, -2, 1f));
    }

    private static void copy(final Activity a, final List<String[]> rows, final boolean alt) {
        String[] choices = { "עברית", "English", "שתי השפות" };
        BaseDialog.builder(a).setTitle("מה להעתיק?").setItems(choices, new DialogInterface.OnClickListener() {
            public void onClick(DialogInterface d, int which) {
                int lang = which == 0 ? 1 : which == 1 ? 0 : 2;
                String s = build(rows, lang, alt).replace("\u200F", "").replace("\u200E", "");
                ((ClipboardManager) a.getSystemService(Context.CLIPBOARD_SERVICE))
                    .setPrimaryClip(ClipData.newPlainText("error", s));
                Toast.makeText(a, "הועתק", Toast.LENGTH_SHORT).show();
            }
        }).show();
    }
}
