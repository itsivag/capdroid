package org.capdroid.test.gles;

import android.app.Activity;
import android.graphics.Bitmap;
import android.opengl.GLES20;
import android.opengl.GLES30;
import android.opengl.GLSurfaceView;
import android.opengl.GLUtils;
import android.os.Bundle;
import android.util.Log;
import android.widget.LinearLayout;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;

import javax.microedition.khronos.egl.EGLConfig;
import javax.microedition.khronos.opengles.GL10;

/** Two GLSurfaceViews, one of OpenGL ES 2 above one of 3, each with a triangle on blue. */
public class Main extends Activity {
    /** Uses EGL and OpenGL ES from native code (lib.c) and says what it found. */
    static native String look();

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        try {
            System.loadLibrary("glestest");
            Log.i("GLESTEST", "native: " + look());
        } catch (Throwable e) {
            Log.i("GLESTEST", "native: " + e);
        }
        LinearLayout all = new LinearLayout(this);
        all.setOrientation(LinearLayout.VERTICAL);
        for (int version : new int[] {2, 3}) {
            GLSurfaceView view = new GLSurfaceView(this);
            view.setEGLContextClientVersion(version);
            view.setRenderer(new Triangle(version));
            all.addView(view, new LinearLayout.LayoutParams(-1, 0, 1));
        }
        setContentView(all);
    }

    /** Points up: green in ES 2, which reads its colour from a Bitmap's texture, and yellow in ES 3. */
    private static class Triangle implements GLSurfaceView.Renderer {
        private final int version;
        private int frames;
        private long begin;
        private final FloatBuffer corners = ByteBuffer.allocateDirect(24).order(ByteOrder.nativeOrder()).asFloatBuffer();

        Triangle(int version) {
            this.version = version;
            corners.put(new float[] {-0.8f, -0.8f, 0.8f, -0.8f, 0, 0.8f}).position(0);
        }

        @Override public void onSurfaceCreated(GL10 gl, EGLConfig config) {
            String head = version == 3 ? "#version 300 es\n" : "";
            String vertex = head + (version == 3 ? "in" : "attribute") + " vec2 p; void main() { gl_Position = vec4(p, 0.0, 1.0); }";
            String fragment = head + "precision mediump float; " + (version == 3
                    ? "out vec4 color; void main() { color = vec4(1.0, 1.0, 0.0, 1.0); }"
                    : "uniform sampler2D t; void main() { gl_FragColor = texture2D(t, vec2(0.5)); }");
            int program = GLES20.glCreateProgram();
            for (int type : new int[] {GLES20.GL_VERTEX_SHADER, GLES20.GL_FRAGMENT_SHADER}) {
                int shader = GLES20.glCreateShader(type);
                GLES20.glShaderSource(shader, type == GLES20.GL_VERTEX_SHADER ? vertex : fragment);
                GLES20.glCompileShader(shader);
                int[] done = new int[1];
                GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, done, 0);
                if (done[0] == 0) Log.i("GLESTEST", "shader: " + GLES20.glGetShaderInfoLog(shader));
                GLES20.glAttachShader(program, shader);
            }
            GLES20.glBindAttribLocation(program, 0, "p");
            GLES20.glLinkProgram(program);
            GLES20.glUseProgram(program);
            if (version == 2) {
                int[] texture = new int[1];
                GLES20.glGenTextures(1, texture, 0);
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture[0]);
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_NEAREST);
                Bitmap green = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888);
                green.eraseColor(0xff00ff00);
                GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, green, 0);
            }
            Log.i("GLESTEST", "ES " + version + ": " + GLES20.glGetString(GLES20.GL_VERSION));
        }

        @Override public void onSurfaceChanged(GL10 gl, int width, int height) {
            GLES20.glViewport(0, 0, width, height);
        }

        @Override public void onDrawFrame(GL10 gl) {
            GLES20.glClearColor(0, 0, 1, 1);
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
            GLES20.glEnableVertexAttribArray(0);
            GLES20.glVertexAttribPointer(0, 2, GLES20.GL_FLOAT, false, 0, corners);
            GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, 3);
            int error = version == 3 ? GLES30.glGetError() : GLES20.glGetError();
            if (error != 0) Log.i("GLESTEST", "ES " + version + " error " + error);
            if (frames == 0) begin = System.nanoTime();
            if (++frames == 61) Log.i("GLESTEST", "ES " + version + " 60 frames in " + (System.nanoTime() - begin) / 1000000 + " ms");
        }
    }
}
