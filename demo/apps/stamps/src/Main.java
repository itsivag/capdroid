package dev.capdroid.stamps;

import android.app.Activity;
import android.os.Bundle;
import android.view.Gravity;
import android.widget.*;

public class Main extends Activity {
    @Override protected void onResume() {
        super.onResume();
        int number = getSharedPreferences("office", 0).getInt("sold", 40);
        LinearLayout all = new LinearLayout(this);
        all.setOrientation(LinearLayout.VERTICAL); all.setGravity(Gravity.CENTER); all.setFitsSystemWindows(true); all.setBackgroundColor(0xFFFBF6EC);
        ImageView picture = new ImageView(this);
        picture.setImageBitmap(Office.stamp(number));
        all.addView(picture, 480, 600);
        TextView text = new TextView(this);
        text.setText("Last stamp sold: No. " + number); text.setTextSize(20); text.setTextColor(0xFF2B2B2B); text.setPadding(0, 48, 0, 0);
        all.addView(text);
        setContentView(all);
    }
}
