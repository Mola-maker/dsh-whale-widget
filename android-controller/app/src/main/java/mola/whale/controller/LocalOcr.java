package mola.whale.controller;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Rect;

import com.google.android.gms.tasks.Tasks;
import com.google.mlkit.vision.common.InputImage;
import com.google.mlkit.vision.text.Text;
import com.google.mlkit.vision.text.TextRecognition;
import com.google.mlkit.vision.text.TextRecognizer;
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.concurrent.TimeUnit;

public class LocalOcr {
    public static JSONObject recognize(byte[] jpeg) throws Exception {
        Bitmap bitmap = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length);
        if (bitmap == null) throw new IllegalArgumentException("CAPTURE_DECODE_FAILED");
        TextRecognizer recognizer = TextRecognition.getClient(new ChineseTextRecognizerOptions.Builder().build());
        try {
            Text result = Tasks.await(recognizer.process(InputImage.fromBitmap(bitmap, 0)), 12, TimeUnit.SECONDS);
            JSONArray lines = new JSONArray();
            for (Text.TextBlock block : result.getTextBlocks()) {
                for (Text.Line line : block.getLines()) {
                    Rect box = line.getBoundingBox();
                    JSONObject value = new JSONObject().put("text", redact(line.getText()));
                    if (box != null) value.put("bounds", new JSONArray(new int[]{box.left, box.top, box.right, box.bottom}));
                    lines.put(value);
                }
            }
            return new JSONObject().put("ok", true).put("engine", "on-device-mlkit-chinese").put("width", bitmap.getWidth()).put("height", bitmap.getHeight()).put("lines", lines);
        } finally { recognizer.close(); bitmap.recycle(); }
    }

    private static String redact(String text) {
        return text.replaceAll("(?<!\\d)(\\d{6})\\d{6,11}(\\d{2,4}[Xx]?)(?!\\d)", "$1********$2")
                .replaceAll("(?<!\\d)(\\d{4})[ -]?\\d{4}[ -]?\\d{4}[ -]?(\\d{4})(?!\\d)", "$1 **** **** $2");
    }
}
