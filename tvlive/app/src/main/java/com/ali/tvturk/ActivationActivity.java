package com.ali.tvturk;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Écran affiché tant que la box n'a pas de code de connexion valide. */
public class ActivationActivity extends Activity {
    private EditText input;
    private TextView message;
    private Button ok;
    private final Handler h = new Handler(Looper.getMainLooper());

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        if (Licence.isActive(this)) {
            openTv();
            return;
        }
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        box.setBackgroundColor(Color.BLACK);
        box.setPadding(80, 60, 80, 60);

        TextView title = new TextView(this);
        title.setText("TV Live\n\nEntrez votre code de connexion");
        title.setTextColor(Color.WHITE);
        title.setTextSize(28);
        title.setGravity(Gravity.CENTER);
        box.addView(title);

        input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_NUMBER);
        input.setTextSize(34);
        input.setTextColor(Color.WHITE);
        input.setHintTextColor(Color.GRAY);
        input.setHint("Code");
        input.setGravity(Gravity.CENTER);
        input.setSingleLine(true);
        input.setImeOptions(EditorInfo.IME_ACTION_DONE);
        input.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            @Override
            public boolean onEditorAction(TextView v, int actionId, KeyEvent e) {
                submit();
                return true;
            }
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(600, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = 40;
        box.addView(input, lp);

        ok = new Button(this);
        ok.setText("Valider");
        ok.setTextSize(24);
        ok.setOnClickListener(new android.view.View.OnClickListener() {
            @Override
            public void onClick(android.view.View v) {
                submit();
            }
        });
        LinearLayout.LayoutParams lb = new LinearLayout.LayoutParams(400, LinearLayout.LayoutParams.WRAP_CONTENT);
        lb.topMargin = 30;
        box.addView(ok, lb);

        message = new TextView(this);
        message.setTextColor(Color.rgb(255, 180, 80));
        message.setTextSize(22);
        message.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams lm = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        lm.topMargin = 30;
        box.addView(message, lm);

        setContentView(box);
        if (Licence.takeExpired(this)) message.setText("Abonnement expiré. Contactez votre fournisseur.");
        input.requestFocus();
    }

    private void submit() {
        final String code = input.getText().toString().trim();
        if (code.isEmpty()) return;
        ok.setEnabled(false);
        message.setText("Vérification…");
        new Thread(new Runnable() {
            @Override
            public void run() {
                final String[] owner = new String[2];
                final int r = Licence.check(ActivationActivity.this, code, true, owner);
                h.post(new Runnable() {
                    @Override
                    public void run() {
                        ok.setEnabled(true);
                        if (r == Licence.OK) {
                            Licence.save(ActivationActivity.this, code, owner[0] == null ? "" : owner[0], owner[1]);
                            Config.clearLocal(ActivationActivity.this);
                            openTv();
                        } else if (r == Licence.FULL) {
                            message.setText("Ce code est déjà utilisé sur le nombre maximum de box.");
                        } else if (r == Licence.EXPIRED) {
                            message.setText("Abonnement expiré. Contactez votre fournisseur.");
                        } else if (r == Licence.REFUSED) {
                            message.setText("Code incorrect ou désactivé.");
                        } else {
                            message.setText("Pas de connexion Internet. Réessayez.");
                        }
                    }
                });
            }
        }).start();
    }

    private void openTv() {
        startActivity(new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        finish();
    }
}
