package io.github.gassanhirra.depthlauncher;

import android.content.Context;
import android.media.tv.TvInputInfo;
import android.media.tv.TvInputManager;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * HDMI / AV inputs with friendly names. If a device on an HDMI port reports its name over HDMI-CEC
 * ("PlayStation 5"), that device replaces its port in the list. You can also rename any input in
 * Customize; that name wins.
 */
final class Inputs {
    private Inputs() { }

    static List<TvInputInfo> list(Context c) {
        TvInputManager tim = (TvInputManager) c.getSystemService(Context.TV_INPUT_SERVICE);
        List<TvInputInfo> out = new ArrayList<>();
        if (tim == null) return out;
        List<TvInputInfo> all = tim.getTvInputList();
        Set<String> parentsWithDevices = new HashSet<>();
        for (TvInputInfo t : all) if (t.getParentId() != null) parentsWithDevices.add(t.getParentId());
        for (TvInputInfo t : all) {
            if (!t.isPassthroughInput() || t.isHidden(c)) continue;
            if (parentsWithDevices.contains(t.getId())) continue; // show the CEC device instead
            out.add(t);
        }
        Collections.sort(out, (x, y) -> baseLabel(c, x, all).compareToIgnoreCase(baseLabel(c, y, all)));
        return out;
    }

    /** The TV has a tuner, so there may be live channels. */
    static boolean tuner(Context c) {
        TvInputManager tim = (TvInputManager) c.getSystemService(Context.TV_INPUT_SERVICE);
        if (tim == null) return false;
        for (TvInputInfo t : tim.getTvInputList()) if (t.getType() == TvInputInfo.TYPE_TUNER && !t.isPassthroughInput()) return true;
        return false;
    }

    static TvInputInfo find(Context c, String id) {
        TvInputManager tim = (TvInputManager) c.getSystemService(Context.TV_INPUT_SERVICE);
        if (tim == null) return null;
        for (TvInputInfo t : tim.getTvInputList()) if (t.getId().equals(id)) return t;
        return null;
    }

    /** Your name for it, else the CEC device name with its port, else the port's label. */
    static String label(Context c, TvInputInfo t) {
        String custom = Prefs.str(c, "inname:" + t.getId(), "");
        if (!custom.isEmpty()) return custom;
        TvInputManager tim = (TvInputManager) c.getSystemService(Context.TV_INPUT_SERVICE);
        return baseLabel(c, t, tim == null ? new ArrayList<>() : tim.getTvInputList());
    }

    /** The label without your custom name ("HDMI 2", or "PlayStation 5 · HDMI 2"). */
    static String baseLabel(Context c, TvInputInfo t, List<TvInputInfo> all) {
        String own = plain(c, t);
        if (t.getParentId() == null) return own;
        Map<String, TvInputInfo> byId = new HashMap<>();
        for (TvInputInfo x : all) byId.put(x.getId(), x);
        TvInputInfo parent = byId.get(t.getParentId());
        return parent == null ? own : own + " · " + plain(c, parent);
    }

    private static String plain(Context c, TvInputInfo t) {
        CharSequence s = t.loadCustomLabel(c);
        if (s == null || s.length() == 0) s = t.loadLabel(c);
        return String.valueOf(s);
    }
}
