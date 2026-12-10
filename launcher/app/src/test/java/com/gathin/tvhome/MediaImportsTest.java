package com.gathin.tvhome;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

import org.junit.Test;

public class MediaImportsTest {
    @Test
    public void fileNamesKeepTheOriginalsAsciiAndAvoidTakenNames() {
        Set<String> none = Collections.emptySet();
        assertEquals("01-aurora.jpg", MediaImports.fileName("01-aurora.jpg", "photo", "jpg", none));
        assertEquals("IMG_2034.jpg", MediaImports.fileName("IMG_2034.JPG", "photo", "jpg", none));
        assertEquals("Trip-2024.jpg", MediaImports.fileName("Trip  2024!.heic", "photo", "jpg", none));
        // A Chinese name has no letters a theme name allows: the fallback, and the original's name is the label.
        assertEquals("photo.jpg", MediaImports.fileName("海边日落.jpg", "photo", "jpg", none));
        assertEquals("video.mkv", MediaImports.fileName("航拍.mkv", "video", "mkv", none));
        Set<String> taken = new HashSet<>(Arrays.asList("photo.jpg", "photo-2.jpg", "ysjf-alps-03.mp4"));
        assertEquals("photo-3.jpg", MediaImports.fileName("海边.jpg", "photo", "jpg", taken));
        assertEquals("YSJF-ALPS-03-2.mp4", MediaImports.fileName("YSJF-ALPS-03.mp4", "video", "mp4", taken));
        assertTrue(ThemeFiles.collectionImage(MediaImports.fileName("a b/c:d.png", "photo", "jpg", none)));
        String longName = MediaImports.fileName("x".repeat(80) + ".jpg", "photo", "jpg", none);
        assertEquals(48 + ".jpg".length(), longName.length());
    }

    @Test
    public void keysCarryKindSizeAndNameBackOut() {
        String key = MediaImports.key(true, "a|b.mp4", 1234);
        MediaImports.Item it = MediaImports.parse(key);
        assertTrue(it.video);
        assertEquals("a|b.mp4", it.name);
        assertEquals(1234, it.size);
        assertTrue(MediaImports.video(key));
        assertFalse(MediaImports.video(MediaImports.key(false, "a.jpg", 1)));
        assertNull(MediaImports.parse("x|1|a.jpg"));
        assertNull(MediaImports.parse("i|one|a.jpg"));
        assertNull(MediaImports.parse("i|1|"));
    }

    @Test
    public void photosShrinkOnlyToWhatStillCoversTheScreen() {
        assertEquals(1f, MediaImports.coverScale(1920, 1080, 1920, 1080), 0f);
        assertEquals(1f, MediaImports.coverScale(1280, 720, 1920, 1080), 0f);    // never enlarged
        assertEquals(0.5f, MediaImports.coverScale(3840, 2160, 1920, 1080), 1e-6f);
        // A tall photo covers the width: 3024x4032 becomes 1920x2560.
        assertEquals(1920f / 3024f, MediaImports.coverScale(3024, 4032, 1920, 1080), 1e-6f);
        assertEquals(1, MediaImports.sampleSize(1f));
        assertEquals(2, MediaImports.sampleSize(0.5f));
        assertEquals(4, MediaImports.sampleSize(0.24f));   // 8000 wide decodes at 2000, then 1920
        assertEquals(1, MediaImports.sampleSize(0.635f));
    }

    @Test
    public void onlyPhotosHomeCanShowAndVideosTheScreenSaverPlays() {
        assertTrue(MediaImports.wanted(item(false, "a.jpg", "image/jpeg", 1920, 1080)));
        assertTrue(MediaImports.wanted(item(false, "a.heic", "image/heic", 0, 0)));     // size unknown: listed
        assertFalse(MediaImports.wanted(item(false, "icon.jpg", "image/jpeg", 120, 120)));
        assertFalse(MediaImports.wanted(item(false, "a.gif", "image/gif", 1920, 1080)));
        assertTrue(MediaImports.wanted(item(true, "clip.MP4", "video/mp4", 3840, 2160)));
        assertFalse(MediaImports.wanted(item(true, "clip.webm", "video/webm", 1920, 1080)));
        assertFalse(MediaImports.wanted(item(true, ".clip.mp4.part", "video/mp4", 1920, 1080)));
    }

    @Test
    public void resolutionNamesTheUsualSizes() {
        assertEquals("4K", MediaImports.resolution(3840, 2160));
        assertEquals("1080p", MediaImports.resolution(1920, 1080));
        assertEquals("1080p", MediaImports.resolution(1080, 1920));
        assertEquals("720p", MediaImports.resolution(1280, 720));
        assertEquals("640×480", MediaImports.resolution(640, 480));
        assertEquals("", MediaImports.resolution(0, 0));
        assertEquals("mkv", MediaImports.extension("A.MKV"));
        assertEquals("IMG_1", MediaImports.stem("IMG_1.jpg"));
    }

    private static MediaImports.Item item(boolean video, String name, String mime, int w, int h) {
        MediaImports.Item it = new MediaImports.Item();
        it.video = video;
        it.name = name;
        it.mime = mime;
        it.width = w;
        it.height = h;
        it.size = 1000;
        return it;
    }
}
