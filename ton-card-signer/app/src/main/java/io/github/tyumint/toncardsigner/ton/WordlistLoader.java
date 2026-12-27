package io.github.tyumint.toncardsigner.ton;

import android.content.Context;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 加载内置在 assets/bip39_english.txt 的 2048 个标准英文助记词表。
 */
public final class WordlistLoader {

    private static volatile List<String> cached;

    private WordlistLoader() { }

    public static List<String> load(Context context) {
        List<String> list = cached;
        if (list != null) return list;
        synchronized (WordlistLoader.class) {
            if (cached != null) return cached;
            try (InputStream is = context.getAssets().open("bip39_english.txt");
                 BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
                List<String> words = new ArrayList<>(2048);
                String line;
                while ((line = br.readLine()) != null) {
                    String w = line.trim();
                    if (!w.isEmpty()) words.add(w);
                }
                if (words.size() != 2048) {
                    throw new IllegalStateException("词表数量异常: " + words.size());
                }
                cached = Collections.unmodifiableList(words);
                return cached;
            } catch (IOException e) {
                throw new IllegalStateException("无法加载助记词词表", e);
            }
        }
    }
}
