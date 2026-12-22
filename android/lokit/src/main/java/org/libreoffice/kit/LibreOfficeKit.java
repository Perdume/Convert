/* -*- Mode: Java; tab-width: 4; indent-tabs-mode: nil; c-basic-offset: 4 -*- */
/*
 * This file is part of the LibreOffice project.
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 */

package org.libreoffice.kit;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.res.AssetManager;
import android.util.Log;

import java.nio.ByteBuffer;

// Native methods in this class are all implemented in
// sal/android/lo-bootstrap.c as the lo-bootstrap library is loaded with
// System.loadLibrary() and Android's JNI works only to such libraries, it
// seems.
public final class LibreOfficeKit
{
    private static String LOGTAG = LibreOfficeKit.class.getSimpleName();
    private static AssetManager mgr;

    // private constructor because instantiating would be meaningless
    private LibreOfficeKit() {
    }

    // Trigger library initialization - as this is done automatically by executing the "static" block, this method remains empty. However we need this to manually (at the right time) can force library initialization.
    public static void initializeLibrary() {
    }

    // Trigger initialization on the JNI - LOKit side.
    private static native boolean initializeNative(String dataDir, String cacheDir, String apkFile, AssetManager mgr);

    public static native ByteBuffer getLibreOfficeKitHandle();

    // Wrapper for putenv()
    public static native void putenv(String string);

    // A method that starts a thread to redirect stdout and stderr writes to
    // the Android logging mechanism, or stops the redirection.
    public static native void redirectStdio(boolean state);

    static boolean initializeDone = false;

    // [convert-engine] 엔진을 앱 안이 아니라 내려받은 엔진 팩(코드 없는 APK)에서 불러온다.
    //   enginePack   : 엔진 팩 파일 경로 — 네이티브 쪽이 이 파일을 mmap 해서 assets 목록을 읽는다
    //   engineAssets : 엔진 팩의 AssetManager — 네이티브 쪽이 assets 내용을 이걸로 읽는다
    //   libPrefix    : .so 를 불러올 위치. "<팩 경로>!/lib/arm64-v8a/" 또는 풀어 둔 폴더 + "/"
    public static synchronized void init(Context context, String enginePack, AssetManager engineAssets, String libPrefix)
    {
        if (initializeDone) {
            return;
        }

        NativeLibLoader.load(libPrefix);

        mgr = engineAssets;

        ApplicationInfo applicationInfo = context.getApplicationInfo();
        String dataDir = applicationInfo.dataDir;
        Log.i(LOGTAG, String.format("Initializing LibreOfficeKit, dataDir=%s\n", dataDir));

        redirectStdio(true);

        String cacheDir = context.getApplicationContext().getCacheDir().getAbsolutePath();

        if (!initializeNative(dataDir, cacheDir, enginePack, mgr)) {
            Log.e(LOGTAG, "Initialize native failed!");
            return;
        }
        initializeDone = true;
    }

    // [convert-engine] 초기화 성공 여부
    public static synchronized boolean isInitialized() {
        return initializeDone;
    }
}

class NativeLibLoader {
        private static boolean done = false;

        // [convert-engine] System.loadLibrary(이름) 대신 엔진 팩 안의 파일을 경로로 불러온다.
        // 순서가 중요하다: 뒤의 라이브러리가 앞의 것을 필요로 한다 (NSS → libc++ → 엔진 본체).
        private static final String[] LIBS = {
            "nspr4", "plds4", "plc4", "nssutil3", "freebl3", "sqlite3", "softokn3", "nss3",
            "nssckbi", "nssdbm3", "smime3", "ssl3", "c++_shared", "lo-native-code",
        };

        protected static synchronized void load(String prefix) {
            if (done)
                return;
            for (String lib : LIBS) {
                System.load(prefix + "lib" + lib + ".so");
            }
            done = true;
        }
}
