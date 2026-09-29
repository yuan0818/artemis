package com.artemis.helper;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;

/** Resolves a drag intent on-device; ContinuousGesture owns dispatch and release. */
final class EdgeDrag {
    private static final Set<String> FIELDS = new HashSet<>(Arrays.asList(
            "kind", "start", "direction", "duration_ms", "hold_ms", "release_delay_ms"));

    private static int integer(Object value, int min, int max) {
        if (!(value instanceof Integer || value instanceof Long))
            throw new IllegalArgumentException("Expected an integer");
        long n = ((Number) value).longValue();
        if (n < min || n > max) throw new IllegalArgumentException("Integer outside allowed range");
        return (int) n;
    }

    private static JSONArray point(int x, int y) {
        return new JSONArray().put(x).put(y);
    }

    private static JSONObject phase(int duration, JSONArray path, JSONArray controls) throws Exception {
        JSONObject pointer = new JSONObject().put("id", 0).put("path", path);
        if (controls != null) pointer.put("control_points", controls);
        return new JSONObject().put("duration_ms", duration)
                .put("pointers", new JSONArray().put(pointer));
    }

    static JSONArray expand(JSONObject args, int width, int height, int longPressMs) throws Exception {
        for (Iterator<String> keys = args.keys(); keys.hasNext();)
            if (!FIELDS.contains(keys.next())) throw new IllegalArgumentException("Unknown edge drag field");
        if (!"drag_to_edge".equals(args.get("kind")) || width < 2 || height < 2)
            throw new IllegalArgumentException("Invalid edge drag or display");
        JSONArray start = args.getJSONArray("start");
        if (start.length() != 2) throw new IllegalArgumentException("Expected start [x,y]");
        int sx = integer(start.get(0), 0, 1000), sy = integer(start.get(1), 0, 1000);
        int duration = integer(args.has("duration_ms") ? args.get("duration_ms") : 800, 1, 5000);
        // Do not silently shorten a device's configured long press to fit the budget.
        int hold = integer(args.has("hold_ms") ? args.get("hold_ms") : (long) longPressMs + 150, 1, 5000);
        int delay = integer(args.has("release_delay_ms") ? args.get("release_delay_ms") : 0, 0, 5000);
        int ex = sx, ey = sy;
        String direction = args.getString("direction");
        switch (direction) {
            case "right": ex = Math.max(980, sx + 1); break;
            case "left": ex = Math.min(20, sx - 1); break;
            case "down": ey = Math.max(980, sy + 1); break;
            case "up": ey = Math.min(20, sy - 1); break;
            default: throw new IllegalArgumentException("Direction must be left, right, up or down");
        }
        if (ex < 0 || ex > 1000 || ey < 0 || ey > 1000)
            throw new IllegalArgumentException("Start is already at the requested display boundary");

        // Modest deterministic curvature toward the screen centre, corrected for aspect ratio.
        // Controls remain ordered on the movement axis so the curve never doubles back.
        boolean horizontal = sx != ex;
        double distancePx = horizontal ? Math.abs(ex - sx) * (width - 1) / 1000.0
                : Math.abs(ey - sy) * (height - 1) / 1000.0;
        double bendPx = Math.min(distancePx * 0.06, Math.min(width - 1, height - 1) * 0.03);
        int bend = (int) Math.round(bendPx * 1000 / (horizontal ? height - 1 : width - 1));
        int cross = horizontal ? sy : sx;
        int curvedCross = Math.max(0, Math.min(1000, cross + (cross <= 500 ? bend : -bend)));
        int c1x = (int) Math.round(sx + (ex - sx) / 3.0);
        int c2x = (int) Math.round(sx + 2 * (ex - sx) / 3.0);
        int c1y = (int) Math.round(sy + (ey - sy) / 3.0);
        int c2y = (int) Math.round(sy + 2 * (ey - sy) / 3.0);
        if (horizontal) { c1y = curvedCross; c2y = curvedCross; }
        else { c1x = curvedCross; c2x = curvedCross; }

        JSONArray phases = new JSONArray()
                .put(phase(hold, new JSONArray().put(point(sx, sy)), null))
                .put(phase(duration, new JSONArray().put(point(sx, sy)).put(point(ex, ey)),
                        new JSONArray().put(point(c1x, c1y)).put(point(c2x, c2y))));
        // Zero is an immediate final lift on the movement stroke, never a zero-duration stroke.
        if (delay > 0) phases.put(phase(delay, new JSONArray().put(point(ex, ey)), null));
        return phases;
    }
}
