//! The few things each platform does its own way: logging and debug settings.

/// A debug setting: `adb shell setprop debug.toporender.<name> <n>` on Android,
/// `TOPO_<NAME>=<n>` elsewhere. Zero when unset.
pub fn setting(name: &str) -> u32 {
    #[cfg(target_os = "android")]
    {
        let key = std::ffi::CString::new(format!("debug.toporender.{name}")).unwrap_or_default();
        let mut value = [0u8; 92];
        let n = unsafe { __system_property_get(key.as_ptr(), value.as_mut_ptr().cast()) };
        return std::str::from_utf8(&value[..n.max(0) as usize]).ok().and_then(|v| v.trim().parse().ok()).unwrap_or(0);
    }
    #[cfg(not(target_os = "android"))]
    std::env::var(format!("TOPO_{}", name.to_uppercase())).ok().and_then(|v| v.parse().ok()).unwrap_or(0)
}

pub fn log(msg: &str) {
    #[cfg(target_arch = "wasm32")]
    web_sys::console::log_1(&msg.into());
    #[cfg(target_os = "android")]
    {
        // stderr goes nowhere on Android; write to logcat.
        let text = std::ffi::CString::new(msg).unwrap_or_default();
        unsafe { __android_log_write(4, c"toporender".as_ptr(), text.as_ptr()) };
    }
    #[cfg(not(any(target_arch = "wasm32", target_os = "android")))]
    eprintln!("{msg}");
}

#[cfg(target_os = "android")]
unsafe extern "C" {
    fn __android_log_write(prio: std::ffi::c_int, tag: *const std::ffi::c_char, text: *const std::ffi::c_char) -> std::ffi::c_int;
    fn __system_property_get(name: *const std::ffi::c_char, value: *mut std::ffi::c_char) -> std::ffi::c_int;
}
