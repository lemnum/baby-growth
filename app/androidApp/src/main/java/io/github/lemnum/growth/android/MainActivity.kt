package io.github.lemnum.growth.android

import android.os.Bundle
import android.widget.Button
import androidx.appcompat.app.AppCompatActivity
import org.json.JSONObject

class MainActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        findViewById<Button>(R.id.btn_open_kuikly).setOnClickListener {
            KuiklyRenderActivity.start(this, "home", JSONObject())
        }
    }
}
