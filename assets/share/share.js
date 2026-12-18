"use strict";

const byId = id => document.getElementById(id);
const pair = byId("pair");
const code = byId("code");
const library = byId("library");
const selection = byId("selection");
const send = byId("send");
const progress = byId("progress");
const storageKey = "sift-transfer-token";
let token = "";
let queue = [];
let linked = false;
let sending = false;

try { token = sessionStorage.getItem(storageKey) || ""; } catch (_) {}
const message = text => { byId("status").textContent = text; };

function paired(value) {
  token = value;
  try {
    if (value) sessionStorage.setItem(storageKey, value);
    else sessionStorage.removeItem(storageKey);
  } catch (_) {}
  pair.hidden = Boolean(token);
  library.hidden = !token;
  if (!token) code.focus();
}

function check(status, body) {
  if (status === 401) paired("");
  if (status < 200 || status >= 300) throw new Error(body || "Transfer failed. Try again.");
  return body;
}

async function request(path, method = "GET", headers = {}) {
  if (token) headers["X-SIFT-Token"] = token;
  const response = await fetch(path, { method, headers, cache: "no-store" });
  return check(response.status, await response.text());
}

function sizeLabel(bytes) {
  if (bytes < 0) return "";
  if (bytes < 1024) return bytes + " B";
  if (bytes < 1024 * 1024) return (bytes / 1024).toFixed(1) + " KiB";
  if (bytes < 1024 * 1024 * 1024) return (bytes / (1024 * 1024)).toFixed(1) + " MiB";
  return (bytes / (1024 * 1024 * 1024)).toFixed(1) + " GiB";
}

async function download(id, name) {
  try {
    const path = await request("/download", "POST", { "X-SIFT-File": id });
    const link = document.createElement("a");
    link.href = path;
    link.download = name;
    document.body.append(link);
    link.click();
    link.remove();
  } catch (error) { message(error.message); }
}

function displayList(list, files, emptyMessage) {
  list.replaceChildren();
  if (!files.length) {
    const row = document.createElement("li");
    row.className = "empty";
    row.textContent = emptyMessage;
    list.append(row);
    return;
  }
  for (const file of files) {
    const row = document.createElement("li");
    const title = document.createElement("span");
    title.textContent = file.name;
    const info = document.createElement("small");
    info.textContent = sizeLabel(file.bytes);
    title.append(info);
    const button = document.createElement("button");
    button.type = "button";
    button.textContent = "Download";
    button.setAttribute("aria-label", "Download " + file.name);
    button.addEventListener("click", () => download(file.id, file.name.split("/").pop()));
    row.append(title, button);
    list.append(row);
  }
}

function updateSend() {
  selection.disabled = sending || !linked;
  send.disabled = sending || !linked || !queue.length;
}

async function refresh() {
  const [writable, ...rows] = (await request("/files")).split("\n");
  linked = writable === "1";
  byId("folder").textContent = linked
    ? "Uploads go to Documents/s3g SIFT/Imports."
    : "Choose the SIFT library folder on the THOR.";
  const files = rows.map(row => {
    const [id, bytes] = row.split("\t");
    return { id, bytes: Number(bytes), name: decodeURIComponent(id) };
  });
  displayList(byId("files"), files, "No files in this library");
  updateSend();
}

pair.addEventListener("submit", async event => {
  event.preventDefault();
  const button = pair.querySelector("button");
  button.disabled = true;
  try {
    paired(await request("/pair", "POST", { "X-SIFT-Code": code.value }));
    code.value = "";
    message("");
    await refresh();
  } catch (error) { message(error.message); }
  finally { button.disabled = false; }
});

byId("refresh").addEventListener("click", async () => {
  try { await refresh(); message(""); }
  catch (error) { message(error.message); }
});

selection.addEventListener("change", () => {
  queue = Array.from(selection.files, file => ({
    file,
    id: Array.from(crypto.getRandomValues(new Uint8Array(16)), n => n.toString(16).padStart(2, "0")).join("")
  }));
  updateSend();
});

function upload(item) {
  return new Promise((resolve, reject) => {
    const xhr = new XMLHttpRequest();
    xhr.open("POST", "/upload");
    xhr.setRequestHeader("X-SIFT-Token", token);
    xhr.setRequestHeader("X-SIFT-Name", encodeURIComponent(item.file.name));
    xhr.setRequestHeader("X-SIFT-Upload", item.id);
    xhr.upload.onprogress = event => { if (event.lengthComputable) progress.value = event.loaded / event.total; };
    xhr.onload = () => {
      try { resolve(check(xhr.status, xhr.responseText)); }
      catch (error) { reject(error); }
    };
    xhr.onerror = () => reject(new Error("Connection lost. Keep SIFT open and try Send again."));
    xhr.send(item.file);
  });
}

byId("upload").addEventListener("submit", async event => {
  event.preventDefault();
  if (sending || !linked || !queue.length) return;
  sending = true;
  updateSend();
  const count = queue.length;
  let saved = "";
  progress.hidden = false;
  try {
    while (queue.length) {
      const next = queue[0];
      progress.value = 0;
      message("Sending " + next.file.name + " (" + (count - queue.length + 1) + " of " + count + ")");
      saved = await upload(next);
      queue.shift();
    }
    selection.value = "";
    await refresh();
    message(count === 1 ? "Received by SIFT · " + saved : "Received by SIFT · " + count + " files");
  } catch (error) {
    message((queue.length ? queue[0].file.name + " · " : "") + error.message);
  } finally {
    sending = false;
    progress.hidden = true;
    updateSend();
  }
});

paired(token);
if (token) refresh().catch(error => message(error.message));
