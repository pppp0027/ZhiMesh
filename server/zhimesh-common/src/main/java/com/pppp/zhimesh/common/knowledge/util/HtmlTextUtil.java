package com.pppp.zhimesh.common.knowledge.util;

import org.jsoup.Jsoup;

/**
 * Strips HTML markup from extracted graph entity/relation attributes via Jsoup.
 */
public final class HtmlTextUtil {

    private HtmlTextUtil() {
    }

    public static String clearStr(String str) {
        org.jsoup.nodes.Document doc = Jsoup.parse(str);
        return doc.text();
    }
}
