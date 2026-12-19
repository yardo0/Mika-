use jni::{objects::{JClass,JString},sys::jstring,JNIEnv};
use url::Url;

pub fn resolve(input: &str, engine: &str) -> String {
    let s = input.trim();
    if s.is_empty() { return "about:blank".to_owned(); }
    if let Ok(mut u) = Url::parse(s) {
        if matches!(u.scheme(), "https" | "http") && u.host_str().is_some() {
            if !u.username().is_empty() || u.password().is_some() { return "about:blank".to_owned(); }
            if u.scheme() == "http" && u.set_scheme("https").is_err() { return "about:blank".to_owned(); }
            return u.to_string();
        }
    }
    if !s.contains(char::is_whitespace) && !s.contains("://") {
        if let Ok(u) = Url::parse(&format!("https://{s}")) {
            if u.username().is_empty() && u.password().is_none() && u.host_str().is_some_and(|h| h.contains('.') || h == "localhost" || h.starts_with('[')) { return u.to_string(); }
        }
    }
    let base = match engine { "Google" => "https://www.google.com/search", "Brave" => "https://search.brave.com/search", _ => "https://duckduckgo.com/" };
    let mut u = Url::parse(base).expect("static search URL");
    u.query_pairs_mut().append_pair("q", s);
    u.to_string()
}
#[no_mangle]
pub extern "system" fn Java_com_mika_browser_NativeCore_resolve(mut env: JNIEnv, _class: JClass, input: JString, engine: JString) -> jstring {
    let a: String = match env.get_string(&input) { Ok(s) => s.into(), Err(_) => return std::ptr::null_mut() };
    let b: String = match env.get_string(&engine) { Ok(s) => s.into(), Err(_) => return std::ptr::null_mut() };
    env.new_string(resolve(&a,&b)).map(|s|s.into_raw()).unwrap_or(std::ptr::null_mut())
}
#[cfg(test)]
mod tests {
    use super::*;
    #[test] fn domain() { assert_eq!(resolve("example.com", "Google"), "https://example.com/"); }
    #[test] fn query() { assert_eq!(resolve("mika browser", "Brave"), "https://search.brave.com/search?q=mika+browser"); }
    #[test] fn unsafe_scheme() { assert!(resolve("javascript:alert(1)", "Google").starts_with("https://www.google.com/search?")); }
    #[test] fn https_upgrade() { assert_eq!(resolve("http://example.com/a", "Google"), "https://example.com/a"); }
    #[test] fn reject_credentials() { assert_eq!(resolve("https://user:password@example.com", "Google"), "about:blank"); }
    #[test] fn https() { assert_eq!(resolve("https://example.com/a", "Google"), "https://example.com/a"); }
}

mod browser;
#[no_mangle]
pub extern "system" fn Java_com_mika_browser_NativeCore_command(mut env: JNIEnv, _class: JClass, request: JString) -> jstring {
    let input: String = match env.get_string(&request) { Ok(s) => s.into(), Err(_) => return std::ptr::null_mut() };
    env.new_string(browser::dispatch(&input)).map(|s|s.into_raw()).unwrap_or(std::ptr::null_mut())
}
