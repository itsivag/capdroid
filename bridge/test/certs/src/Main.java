package dev.apkbox.certs;

import android.app.Activity;
import android.net.http.X509TrustManagerExtensions;
import android.os.Bundle;
import android.util.Log;
import java.io.FileInputStream;
import java.io.InputStream;
import java.security.KeyStore;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;

/** Says whether this app trusts a site's certificate, as a web view would ask. */
public class Main extends Activity {
    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        try (InputStream in = new FileInputStream(getIntent().getStringExtra("site"))) {
            X509Certificate site = (X509Certificate) CertificateFactory.getInstance("X.509").generateCertificate(in);
            TrustManagerFactory factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
            factory.init((KeyStore) null);
            X509TrustManager manager = (X509TrustManager) factory.getTrustManagers()[0];
            String answer;
            try {
                new X509TrustManagerExtensions(manager).checkServerTrusted(new X509Certificate[] {site}, "RSA", "shop.example.com");
                answer = "trusted";
            } catch (CertificateException e) {
                answer = "refused";
            }
            Log.i("CERTS", "site " + answer + ", authorities " + manager.getAcceptedIssuers().length);
        } catch (Exception e) {
            Log.i("CERTS", "failed", e);
        }
        finish();
    }
}
