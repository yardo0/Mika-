use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use std::{collections::BTreeMap, sync::{Mutex, OnceLock}};

const MAX_TABS: usize = 100;
const MAX_HISTORY: usize = 200;
const MAX_FAVORITES: usize = 500;
const MAX_CLOSED: usize = 20;
#[derive(Clone, Serialize)]
struct Tab { id: u32, private: bool, url: String, title: String, back: bool, forward: bool, used: u64 }
#[derive(Default, Deserialize, Serialize)]
#[serde(default)]
struct Stored { history: Vec<String>, favorites: Vec<String>, settings: BTreeMap<String, Value> }
#[derive(Default)]
struct Browser { tabs: Vec<Tab>, active: Option<u32>, next: u32, clock: u64, data: Stored, closed: Vec<Tab> }
impl Browser {
    fn tab_mut(&mut self, id: u32) -> Option<&mut Tab> { self.tabs.iter_mut().find(|t| t.id == id) }
    fn select(&mut self, id: u32) {
        self.clock += 1; let now = self.clock;
        if let Some(t) = self.tab_mut(id) { t.used = now; self.active = Some(id); }
    }
    fn add(&mut self, private: bool) -> bool {
        if self.tabs.len() >= MAX_TABS { return false; }
        self.next += 1; let id = self.next;
        self.tabs.push(Tab { id, private, url: "about:blank".into(), title: "Nouvel onglet".into(), back: false, forward: false, used: 0 }); self.select(id); true
    }
    fn close(&mut self, id: u32) {
        if let Some(t) = self.tabs.iter().find(|t| t.id == id) {
            if !t.private && allowed_navigation(&t.url) && t.url != "about:blank" {
                self.closed.insert(0, t.clone());
                self.closed.truncate(MAX_CLOSED);
            }
        }
        self.tabs.retain(|t| t.id != id);
        if self.active == Some(id) { self.active = self.tabs.iter().max_by_key(|t| t.used).map(|t| t.id); }
        if self.tabs.is_empty() { self.add(false); }
    }
    fn reopen(&mut self) -> bool {
        if self.tabs.len() >= MAX_TABS || self.closed.is_empty() { return false; }
        let mut t = self.closed.remove(0);
        self.next += 1; t.id = self.next;
        t.back = false; t.forward = false;
        let id = t.id;
        self.tabs.push(t); self.select(id); true
    }
    fn snapshot(&self) -> Value { json!({"tabs":self.tabs,"active":self.active}) }
    fn evict(&self, live: &[u32], cap: usize) -> Vec<u32> {
        let mut candidates: Vec<_> = live.iter().copied().filter(|id| Some(*id) != self.active).collect();
        candidates.sort_by_key(|id| self.tabs.iter().find(|t| t.id == *id).map_or(0, |t| t.used));
        let active_live = live.iter().any(|id| Some(*id) == self.active);
        // Reserve a slot for the active tab even before Kotlin opens it.
        let total = live.len() + usize::from(!active_live && self.active.is_some());
        candidates.truncate(total.saturating_sub(cap.max(1))); candidates
    }
    fn location(&mut self, id: u32, url: String) {
        if let Some(t) = self.tab_mut(id) {
            t.url = url.clone(); let public = !t.private;
            if public && self.data.settings.get("saveHistory").and_then(Value::as_bool) == Some(true) && web_url(&url) { insert(&mut self.data.history, url, MAX_HISTORY); }
        }
    }
    fn run(&mut self, q: Value) -> Value {
        let op = q["op"].as_str().unwrap_or("");
        let id = q["id"].as_u64().unwrap_or(0) as u32;
        match op {
            "init" => { *self = Self::default(); self.data = serde_json::from_str(q["stored"].as_str().unwrap_or("")).unwrap_or_default(); if self.data.settings.get("saveHistory").and_then(Value::as_bool) != Some(true) { self.data.history.clear(); } self.data.history.truncate(MAX_HISTORY); self.data.favorites.truncate(MAX_FAVORITES); self.add(false); }
            "new" => { if !self.add(q["private"].as_bool().unwrap_or(false)) { return json!({"error":"Limite de 100 onglets"}); } }
            "select" => self.select(id),
            "close" => self.close(id),
            "reopen" => { if !self.reopen() { return json!({"error":"Aucun onglet à restaurer ou limite atteinte"}); } }
            "closedCount" => return json!(self.closed.len()),
            "location" => self.location(id, q["url"].as_str().unwrap_or("about:blank").into()),
            "title" => { if let Some(t) = self.tab_mut(id) { t.title = q["title"].as_str().unwrap_or("Nouvel onglet").chars().take(512).collect(); } }
            "nav" => { if let Some(t) = self.tab_mut(id) { if let Some(v) = q["back"].as_bool() { t.back = v; } if let Some(v) = q["forward"].as_bool() { t.forward = v; } } }
            "evict" => { let live: Vec<u32> = serde_json::from_value(q["live"].clone()).unwrap_or_default(); return json!(self.evict(&live,q["cap"].as_u64().unwrap_or(1) as usize)); }
            "favorite" => { if let Some(t) = self.tabs.iter().find(|t| Some(t.id) == self.active) { if !t.private && web_url(&t.url) { insert(&mut self.data.favorites,t.url.clone(),MAX_FAVORITES); } } }
            "removeFavorite" => { if let Some(url) = q["url"].as_str() { self.data.favorites.retain(|v| v != url); } }
            "clearHistory" => { self.data.history.clear(); self.closed.clear(); },
            "resetBrowsing" => { self.tabs.clear(); self.closed.clear(); self.active = None; self.data.history.clear(); self.add(false); },
            "allowNavigation" => return json!(allowed_navigation(q["url"].as_str().unwrap_or(""))),
            "stored" => return json!(self.data),
            "urls" => return if q["key"] == "favorites" { json!(self.data.favorites) } else { json!(self.data.history) },
            "get" => return self.data.settings.get(q["key"].as_str().unwrap_or("")).cloned().unwrap_or(Value::Null),
            "set" => { if let Some(k) = q["key"].as_str() { self.data.settings.insert(k.into(),q["value"].clone()); if k == "saveHistory" && q["value"].as_bool() != Some(true) { self.data.history.clear(); self.closed.clear(); } } }
            "active" => return json!(self.active),
            "tab" => return json!(self.tabs.iter().find(|t| t.id == id)),
            "count" => return json!(self.tabs.len()),
            "snapshot" => return self.snapshot(),
            _ => return json!({"error":"Commande inconnue"}),
        }
        json!({"ok":true})
    }
}
fn allowed_navigation(s: &str) -> bool {
    if s == "about:blank" { return true; }
    url::Url::parse(s).is_ok_and(|u| u.scheme() == "https" && u.host_str().is_some() && u.username().is_empty() && u.password().is_none())
}
fn web_url(s: &str) -> bool { url::Url::parse(s).is_ok_and(|u| matches!(u.scheme(),"http"|"https") && u.host_str().is_some()) }
fn insert(list: &mut Vec<String>, value: String, max: usize) { list.retain(|s| s != &value); list.insert(0,value); list.truncate(max); }
static CORE: OnceLock<Mutex<Browser>> = OnceLock::new();
pub fn dispatch(input: &str) -> String {
    let Ok(q) = serde_json::from_str(input) else { return json!({"error":"JSON invalide"}).to_string(); };
    match CORE.get_or_init(|| Mutex::new(Browser::default())).lock() { Ok(mut b) => b.run(q).to_string(), Err(_) => json!({"error":"Core indisponible"}).to_string() }
}
#[cfg(test)]
mod tests {
    use super::*;
    #[test] fn lru_keeps_active_and_reserves_slot() { let mut b = Browser::default(); b.add(false); b.add(false); b.add(false); assert_eq!(b.evict(&[1,2],1),vec![1,2]); assert_eq!(b.evict(&[1,2,3],2),vec![1]); b.select(1); assert_eq!(b.evict(&[1,2,3],1),vec![2,3]); }
    #[test] fn history_opt_in_and_erasure() { let mut b = Browser::default(); b.add(false); b.location(1,"https://example.org/a".into()); assert!(b.data.history.is_empty()); b.run(json!({"op":"set","key":"saveHistory","value":true})); b.location(1,"https://example.org/b".into()); assert_eq!(b.data.history.len(),1); b.run(json!({"op":"set","key":"saveHistory","value":false})); assert!(b.data.history.is_empty()); }
    #[test] fn navigation_policy() { assert!(allowed_navigation("https://example.org")); assert!(allowed_navigation("about:blank")); for u in ["http://example.org", "file:///etc/passwd","javascript:alert(1)","intent://test","data:text/html,x","https://user:pass@example.org"] { assert!(!allowed_navigation(u)); } }
    #[test] fn private_not_saved() { let mut b = Browser::default(); b.add(true); b.run(json!({"op":"set","key":"saveHistory","value":true})); b.location(1,"https://private.example".into()); b.run(json!({"op":"favorite"})); assert!(b.data.history.is_empty()); assert!(b.data.favorites.is_empty()); assert!(!serde_json::to_string(&b.data).unwrap().contains("private.example")); }
    #[test] fn history_bounded_and_deduplicated() { let mut b = Browser::default(); b.add(false); b.run(json!({"op":"set","key":"saveHistory","value":true})); for i in 0..250 { b.location(1,format!("https://example.org/{i}")); } b.location(1,"https://example.org/249".into()); assert_eq!(b.data.history.len(),200); assert_eq!(b.data.history[0],"https://example.org/249"); }
    #[test] fn close_selects_recent() { let mut b = Browser::default(); b.add(false); b.add(false); b.add(false); b.select(1); b.close(1); assert_eq!(b.active,Some(3)); }
    #[test] fn reopen_normal_not_private_and_no_disk_storage() {
        let mut b = Browser::default(); b.add(false); b.location(1,"https://example.org/closed".into());
        b.add(true); b.location(2,"https://private.example/secret".into());
        b.close(2); assert!(b.closed.is_empty()); b.close(1); assert_eq!(b.closed.len(),1);
        assert!(!serde_json::to_string(&b.data).unwrap().contains("example"));
        assert!(b.reopen()); let t = b.tabs.iter().find(|t| Some(t.id)==b.active).unwrap();
        assert_eq!(t.url,"https://example.org/closed"); assert!(!t.private); assert!(!t.back && !t.forward);
        assert!(!b.reopen());
    }
    #[test] fn clear_closed_and_remove_favorite() {
        let mut b = Browser::default(); b.add(false); b.location(1,"https://example.org".into());
        b.run(json!({"op":"favorite"})); assert_eq!(b.data.favorites.len(),1);
        b.run(json!({"op":"removeFavorite","url":"https://example.org"})); assert!(b.data.favorites.is_empty());
        b.close(1); assert_eq!(b.closed.len(),1);
        b.run(json!({"op":"clearHistory"})); assert!(b.closed.is_empty()); assert!(!b.reopen());
    }
    #[test] fn tab_limit() { let mut b = Browser::default(); for _ in 0..MAX_TABS { assert!(b.add(false)); } assert!(!b.add(false)); }
}
