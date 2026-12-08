package app.f1rth;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.*;
import android.graphics.drawable.*;

/** Small native palette/icon layer; no external UI or font downloads. */
final class F1rthUi {
    final int paper, card, ink, muted, line, green, onGreen, sage, sageInk, outgoing, clay, peach, danger;
    final boolean dark;
    F1rthUi(Context context) {
        String theme = context.getSharedPreferences("appearance", Context.MODE_PRIVATE).getString("theme", "system");
        dark = theme.equals("dark") || theme.equals("system") && (context.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        paper = dark ? 0xff202b24 : 0xfff8f6f0; card = dark ? 0xff29362d : 0xfffffdf8;
        ink = dark ? 0xffeceee0 : 0xff263d34; muted = dark ? 0xffadb6a7 : 0xff5e6b60;
        line = dark ? 0xff3b493e : 0xffe1e5da; green = dark ? 0xffb0cba6 : 0xff2c634c;
        onGreen = dark ? 0xff1c3325 : 0xfffffdf7; sage = dark ? 0xff344639 : 0xffe5ecdf;
        sageInk = dark ? 0xffc7ddbb : 0xff355b45; outgoing = dark ? 0xff3d5540 : 0xffdce9d7;
        clay = dark ? 0xffd99c76 : 0xffa2593c; peach = dark ? 0xff49382d : 0xfff2e6db; danger = dark ? 0xffecaaa1 : 0xffa54b43;
    }
    static final class Icon extends Drawable {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final String name;
        Icon(String name, int color) { this.name = name; paint.setColor(color); paint.setStyle(Paint.Style.STROKE); paint.setStrokeWidth(1.7f); paint.setStrokeCap(Paint.Cap.ROUND); paint.setStrokeJoin(Paint.Join.ROUND); }
        private void path(Canvas c, float... points) { Path p = new Path(); p.moveTo(points[0], points[1]); for (int i=2;i<points.length;i+=2) p.lineTo(points[i],points[i+1]); c.drawPath(p,paint); }
        @Override public void draw(Canvas canvas) {
            canvas.save(); Rect r = getBounds(); canvas.translate(r.left,r.top); canvas.scale(r.width()/24f,r.height()/24f);
            switch (name) {
                case "f1rth": path(canvas,3,9,7,6,11,9,15,12,19,9,21,7); path(canvas,3,15,7,12,11,15,15,18,19,15,21,13); break;
                case "shield": path(canvas,12,3,4,6,4,12,6,17,12,21,18,17,20,12,20,6,12,3); path(canvas,8,12,11,15,16,9); break;
                case "lock": canvas.drawRoundRect(5,10,19,21,3,3,paint); canvas.drawArc(8,3,16,13,180,180,false,paint); path(canvas,12,15,12,17); break;
                case "waves": canvas.drawCircle(12,12,2,paint); canvas.drawArc(6,6,18,18,135,90,false,paint); canvas.drawArc(6,6,18,18,-45,90,false,paint); canvas.drawArc(1,1,23,23,135,90,false,paint); canvas.drawArc(1,1,23,23,-45,90,false,paint); break;
                case "settings": path(canvas,4,7,20,7); path(canvas,4,17,20,17); canvas.drawCircle(9,7,3,paint); canvas.drawCircle(15,17,3,paint); break;
                case "back": path(canvas,14,5,7,12,14,19); path(canvas,7,12,21,12); break;
                case "close": path(canvas,6,6,18,18); path(canvas,6,18,18,6); break;
                case "send": path(canvas,5,12,12,5,19,12); path(canvas,12,5,12,20); break;
                case "chevron": path(canvas,9,5,16,12,9,19); break;
                case "check": path(canvas,5,12,9,16,19,6); break;
                default: canvas.drawCircle(12,12,9,paint); path(canvas,12,11,12,17); canvas.drawPoint(12,7,paint);
            }
            canvas.restore();
        }
        @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); }
        @Override public void setColorFilter(ColorFilter filter) { paint.setColorFilter(filter); }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }
}
