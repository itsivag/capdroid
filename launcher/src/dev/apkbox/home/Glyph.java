package dev.apkbox.home;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.drawable.Drawable;

/** Simple line icons, drawn on a 24 x 24 grid. */
final class Glyph extends Drawable {
  static final String SEARCH = "o 10.5 10.5 6 m 15 15 l 20 20", CLOSE = "m 6 6 l 18 18 m 18 6 l 6 18",
      DOWN = "m 7 10 l 12 15 l 17 10", UP = "m 7 14 l 12 9 l 17 14",
      OPEN = "m 11 5 l 5 5 l 5 19 l 19 19 l 19 13 m 14 5 l 19 5 l 19 10 m 19 5 l 11 13",
      HOME = "m 4 11 l 12 4 l 20 11 m 6.5 9.5 l 6.5 19.5 l 17.5 19.5 l 17.5 9.5",
      REMOVE = "o 12 12 8 m 8.5 12 l 15.5 12",
      DOCK = "m 7 3.5 l 17 3.5 l 17 20.5 l 7 20.5 l 7 3.5 m 10 16.5 l 14 16.5",
      PICTURE = "m 4 5 l 20 5 l 20 19 l 4 19 l 4 5 m 5 17 l 10 11.5 l 13.5 15 l 16 12.5 l 19 16 o 15.5 8.8 1",
      APPS = "o 6 6 1 o 12 6 1 o 18 6 1 o 6 12 1 o 12 12 1 o 18 12 1 o 6 18 1 o 12 18 1 o 18 18 1",
      WIDGETS = "m 4 4 l 11 4 l 11 11 l 4 11 l 4 4 m 4 14 l 11 14 l 11 20 l 4 20 l 4 14 m 14 4 l 20 4 l 20 20 l 14 20 l 14 4",
      BIN = "m 5 7 l 19 7 m 9.5 7 l 9.5 4.5 l 14.5 4.5 l 14.5 7 m 6.8 7 l 7.8 19.5 l 16.2 19.5 l 17.2 7 m 10.3 10.5 l 10.6 16 m 13.7 10.5 l 13.4 16",
      ALERT = "o 12 12 8.5 m 12 7.5 l 12 12.8 m 12 16 l 12 16.1",
      SEND = "m 4 5 l 20 12 l 4 19 l 6.5 12 l 4 5 m 6.5 12 l 12 12", CHECK = "m 5 12.5 l 10 17.5 l 19 7.5", BACK = "m 14 6 l 8 12 l 14 18",
      MOON = "m 20 14.5 c 18.8 15 17.6 15.3 16.3 15.3 c 11.8 15.3 8.7 12.2 8.7 7.7 c 8.7 6.4 9 5.2 9.5 4 c 6.2 5.2 4 8.3 4 12 c 4 16.7 7.3 20 12 20 c 15.7 20 18.8 17.8 20 14.5",
      TURN = "m 19 12 c 19 16 16 19 12 19 c 8 19 5 16 5 12 c 5 8 8 5 12 5 c 14.7 5 16.8 6.2 18.2 8 m 18.4 3.8 l 18.4 8.2 l 14 8.2",
      SCREENS = "m 11 19 l 3 19 l 3 5 l 19 5 l 19 8 m 14 11 l 21 11 l 21 20 l 14 20 l 14 11",
      SPEAKER = "m 4 10 l 7.5 10 l 12 6 l 12 18 l 7.5 14 l 4 14 l 4 10 m 15 9.5 c 16.5 10.8 16.5 13.2 15 14.5 m 17.3 7 c 20.5 9.8 20.5 14.2 17.3 17",
      MUTED = "m 4 10 l 7.5 10 l 12 6 l 12 18 l 7.5 14 l 4 14 l 4 10 m 16 10 l 20 14 m 20 10 l 16 14",
      WIFI = "m 3.5 9.5 c 8.5 5 15.5 5 20.5 9.5 m 6.5 13 c 9.8 10 14.2 10 17.5 13 m 9.5 16.3 c 11 15 13 15 14.5 16.3 m 12 19 l 12 19.1",
      BATTERY = "m 4 8 l 18.5 8 l 18.5 16 l 4 16 l 4 8 m 21 11 l 21 13 m 7 11 l 7 13 m 10 11 l 10 13 m 13 11 l 13 13 m 15.5 11 l 15.5 13",
      BELL = "m 5 17 l 19 17 l 17 14.5 l 17 10 l 15.3 6.6 l 12 5.2 l 8.7 6.6 l 7 10 l 7 14.5 l 5 17 m 10.5 20 l 13.5 20";

  private final Path path = new Path();
  private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final int size;

  Glyph(String shape, int colour, int size) {
    this.size = size;
    paint.setColor(colour);
    paint.setStyle(Paint.Style.STROKE);
    paint.setStrokeWidth(2);
    paint.setStrokeCap(Paint.Cap.ROUND);
    paint.setStrokeJoin(Paint.Join.ROUND);
    String[] word = shape.split(" ");
    for (int i = 0; i < word.length; ) {
      char what = word[i++].charAt(0);
      float x = Float.parseFloat(word[i++]), y = Float.parseFloat(word[i++]);
      if (what == 'm') path.moveTo(x, y);
      else if (what == 'l') path.lineTo(x, y);
      else if (what == 'c') path.cubicTo(x, y, Float.parseFloat(word[i++]), Float.parseFloat(word[i++]), Float.parseFloat(word[i++]), Float.parseFloat(word[i++]));
      else path.addCircle(x, y, Float.parseFloat(word[i++]), Path.Direction.CW);
    }
  }

  @Override public void draw(Canvas canvas) {
    int save = canvas.save();
    canvas.translate(getBounds().left, getBounds().top);
    canvas.scale(getBounds().width() / 24f, getBounds().height() / 24f);
    canvas.drawPath(path, paint);
    canvas.restoreToCount(save);
  }
  @Override public int getIntrinsicWidth() { return size; }
  @Override public int getIntrinsicHeight() { return size; }
  @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); }
  @Override public void setColorFilter(ColorFilter filter) { paint.setColorFilter(filter); }
  @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}
