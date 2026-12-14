package com.aelyf.musetalk

/**
 * Konfigurasi proyek Supabase MILIKMU — isi sebelum build.
 *
 * Aplikasi ini TIDAK membaca URL/kunci dari layar login: keduanya
 * di-hardcode di sini (layar login hanya meminta email + sandi Auth).
 * Isi SB_URL dengan URL proyek Supabase-mu dan SB_KEY dengan kunci
 * ANON proyekmu (Dashboard -> Project Settings -> API). Jangan pernah
 * memakai kunci service_role di aplikasi, dan jangan commit nilai asli
 * ke repo publik.
 */
object Config {
    const val SB_URL = "https://ISI-PROYEK-KAMU.supabase.co"
    const val SB_KEY = "ISI_KUNCI_ANON_KAMU"
}
