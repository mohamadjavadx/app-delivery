"use strict";
const $ = (s) => document.querySelector(s);
const clean = (s) =>
  String(s ?? "").replace(
    /[&<>"']/g,
    (c) =>
      ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" })[
        c
      ],
  );
const paths = {
  up: "M12 16V3m-5 5 5-5 5 5 M4 15v4a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2v-4",
  down: "M12 3v13m-5-5 5 5 5-5 M4 15v4a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2v-4",
  box: "m12 2 9 5v10l-9 5-9-5V7z M3 7l9 5 9-5 M12 12v10 M7.5 4.5l9 5",
  grid: "M3 3h7v7H3zM14 3h7v7h-7zM3 14h7v7H3zM14 14h7v7h-7z",
  layer: "m2 7 10-5 10 5-10 5zM2 12l10 5 10-5M2 17l10 5 10-5",
  search: "M17.5 10.5a7 7 0 1 1-14 0 7 7 0 1 1 14 0ZM16 16l5 5",
  branch:
    "M6 3v13m0 0a2.5 2.5 0 1 0 0 5 2.5 2.5 0 0 0 0-5ZM18 3a2.5 2.5 0 1 0 0 5 2.5 2.5 0 1 0 0-5ZM18 8c0 7-12 3-12 8",
  pin: "M15 3l6 6-2 1-4.5 4.5-.5 4L5.5 10l4-.5L14 5zM9.5 14.5 3 21",
  qr: "M3 3h7v7H3zM14 3h7v7h-7zM3 14h7v7H3zM14 14h2v2h-2zM20 14h1v3M14 20v1h3M20 20h1v1h-1zM6.5 6.5h.01M17.5 6.5h.01M6.5 17.5h.01",
  link: "M10 13a4.8 4.8 0 0 0 7 .4l3-3a4.9 4.9 0 0 0-7-7L11 5.5M14 11a4.8 4.8 0 0 0-7-.4l-3 3a4.9 4.9 0 0 0 7 7l2-2",
  v: "m6 9 6 6 6-6",
  right: "m9 6 6 6-6 6",
  back: "m10 5-7 7 7 7M3 12h18",
  sort: "M12 4v16m-6-6 6 6 6-6",
  edit: "m15 5 4 4M4 16 17 3a2.83 2.83 0 0 1 4 4L8 20l-5 1z",
  trash: "M3 6h18M5 6l1 15h12l1-15M9 6V3h6v3m-5 4v7m4-7v7",
  eye: "M2 12Q12 -3 22 12Q12 27 2 12ZM15 12a3 3 0 1 1-6 0 3 3 0 1 1 6 0Z",
  user: "M16 7a4 4 0 1 1-8 0 4 4 0 0 1 8 0ZM4 21c0-9 16-9 16 0",
  exit: "M10 3H4v18h6m-1-9h12m-4-4 4 4-4 4",
  x: "M6 6l12 12M18 6 6 18",
  file: "M14 2H5v20h14V7zM14 2v6h5M9 12h6m-6 4h6",
  external: "M14 4h6v6M20 4l-9 9m-1-8H4v15h15v-6",
  pause: "M8 5v14m8-14v14",
  play: "m7 4 12 8-12 8z",
  check: "m4 12 5 5L20 6",
  plus: "M5 12h14M12 5v14",
  wifi: "m3 3 18 18M3 9q1-1 3-2m5-1q6-1 10 3M6 13q2-2 5-2m6 1 1 1m-9 4q3-3 6 0m-3 3h.01",
};
function icon(name) {
  return `<svg class="ico" viewBox="0 0 24 24" aria-hidden="true"><path d="${paths[name]}"/></svg>`;
}
const basePath = document.body.dataset.base || "";
const listPath = basePath.endsWith("/builds") ? basePath : basePath + "/builds";
const logo = `<a href="${listPath}" class="brand"><svg class="mark" viewBox="0 0 36 36" aria-hidden="true"><rect width="36" height="36" rx="10" fill="#2159cf"/><path d="M7 23l11 5.7L29 23M7 18l11 5.7L29 18" stroke="#b5d5ff" stroke-width="2.1" stroke-linecap="round" stroke-linejoin="round" fill="none"/><path d="M7 12.6 18 7l11 5.6L18 18.4Z" fill="white"/></svg>App Delivery</a>`;
const choice = (options, sel) =>
  options
    .map((s) => `<option ${sel == s ? "selected" : ""}>${clean(s)}</option>`)
    .join("");
const select = (name, list, val, blank = "", ic = "") =>
  `<div class="select">${ic ? icon(ic) : ""}<select name="${name}" aria-label="${blank || name}">${blank ? `<option value="">${blank}</option>` : ""}${choice(list, val)}</select>${icon("v")}</div>`;
const types = ["Stage", "Prelive", "Live"];
function notify(message) {
  const t = $("#toast");
  clearTimeout(toastTimer);
  t.textContent = message;
  t.hidden = false;
  toastTimer = setTimeout(() => (t.hidden = true), 3400);
}
const action = (name, label, ic = "", cls = "btn", id = "") =>
  `<button type="button" class="${cls}" data-do="${name}" data-id="${id}">${ic ? icon(ic) : ""}${label}</button>`;
const square = (name, label, ic, id) =>
  `<button class="flat" aria-label="${label}" title="${label}" data-do="${name}" data-id="${id}">${icon(ic)}</button>`;
const badge = (t) => `<span class="badge ${t.toLowerCase()}">${t}</span>`;
const modal = $("#modal");
function pop(title, body) {
  modal.innerHTML = `<div class="stack"><div class="between"><h2>${clean(title)}</h2>${square("close", "Close", "x", "")}</div>${body}</div>`;
  if (!modal.open) modal.showModal();
}
const slab = (a, b = "") =>
  `<div class="heading"><div class="title"><h1>${a}</h1></div>${b}</div>`;
const back = `<a class="back" href="${listPath}">${icon("back")}Builds</a>`;
function mast(p) {
  const tabs = ["Builds", ...(qa ? [] : ["Applications", "Users", "Settings"])]
    .map(
      (tab) =>
        `<a href="${tab === "Builds" ? listPath : basePath + "/" + tab.toLowerCase()}" class="${p === tab.toLowerCase() || (tab === "Builds" && ["upload", "edit"].includes(p)) ? "current" : ""}">${tab}</a>`,
    )
    .join("");
  return `<header><div class="wrap mast">${logo}<nav class="nav">${tabs}</nav><div class="profile"><button data-do="profile" class="profile" aria-expanded="false" aria-label="Account and navigation"><span class="avatar">${clean(user.name.slice(0, 2).toUpperCase())}</span><span class="small">${qa ? "QA" : "Developer"}</span>${icon("v")}</button><div class="pop card" hidden><div class="mobile" style="width:100%;flex-direction:column">${tabs}</div><a href="${basePath}/account">${icon("user")} My account</a><button data-do="logout">${icon("exit")} Sign out</button></div></div></div></header>`;
}
function list() {
  return `<div class="heading"><div class="title"><h1>Builds</h1><span id="count" class="count"></span></div>${qa ? "" : `<a class="primary" href="${basePath}/upload">${icon("up")}${savedId() ? "Resume upload" : "Upload build"}</a>`}</div>
<div class="tools">
<div class="search">${icon("search")}<input id="search" type="search" aria-label="Search title, branch or version code" value="${clean(filter.q)}" placeholder="Search title, branch or version code"><kbd>/</kbd></div>
${select("app", applications, filter.app, "All apps", "grid")}${select("type", types, filter.type, "All types", "layer")}${select("branch", [...new Set(builds.map((b) => b.branch))], filter.branch, "All branches", "branch")}
<button class="btn ${filter.pin ? "selected" : ""}" aria-label="Pinned builds" aria-pressed="${!!filter.pin}" data-do="pinned">${icon("pin")}Pinned</button>
</div><section class="list card" aria-label="Builds"><div class="thead grid"><span>Build</span><span>Type</span><span class="version">Version code</span><span>Size</span><span class="cluster">Uploaded ${icon("sort")}</span><span></span></div><div id="items"></div></section>
<div id="end" class="between footnote"></div>`;
}
function renderList() {
  let shown = builds.filter(
    (b) =>
      (!filter.pin || b.pin) &&
      ["type", "app", "branch"].every(
        (k) => !filter[k] || b[k] === filter[k],
      ) &&
      [b.title, b.version || "", b.branch]
        .join(" ")
        .toLowerCase()
        .includes((filter.q || "").trim().toLowerCase()),
  );
  $("#count").textContent = shown.length;
  $("#end").innerHTML =
    `<span>Showing ${shown.length} of ${builds.length} builds</span>${Object.values(filter).some(Boolean) ? action("clear", "Clear filters", "", "link") : ""}`;
  $("#items").innerHTML =
    shown
      .map((b) => {
        let open = expanded === b.id;
        return `<article class="item ${open ? "open" : ""}" id="b${b.id}"><div class="grid">
 <button type="button" class="summary" aria-expanded="${open}" aria-controls="det${b.id}" data-do="toggle" data-id="${b.id}">${icon("right")}<span class="titlebox">
 <span class="mobile muted">${badge(b.type)}${b.version ? `<span>Code ${b.version}</span><i class="dot"></i>` : ""}${b.time}</span>
 <span class="btitle"><span class="clip">${clean(b.title || b.branch)}</span>${b.pin ? icon("pin") : ""}</span>
 <span class="desc"><span>${clean(b.app)}</span>${b.title ? `<i class="dot"></i>${icon("branch")}<span class="clip">${clean(b.branch)}</span>` : ""}</span>
 </span></button>${badge(b.type)}<span class="cell version">${b.version || ""}</span><span class="cell">${b.size} MB</span><span class="cell">${b.time}</span>
 <div class="actions">${action("download", `Download<span class="mobile">· ${b.size} MB</span>`, "down", "down", b.id)}${square("qr", "Show QR code", "qr", b.id)}${square("copy", "Copy build link", "link", b.id)}</div></div>
 <div id="det${b.id}" ${open ? "" : "hidden"} class="info"><div class="exp"><div><b class="small">Release notes</b><p class="note">${clean(b.note || "No description added.")}</p>
 <div class="row">${b.jira ? action("jira", clean(b.jira.startsWith("http") ? "Jira issue" : b.jira), "external", "link", b.id) : ""}${action("latest", "Copy latest link", "link", "link", b.id)}</div></div>
 <div class="data"><span>Build ID</span><span>#${b.id}</span><span>Uploaded</span><span>${clean(new Date(b.created).toLocaleString())}</span><span>File</span><span>${clean(b.filename)}</span><span>Uploaded by</span><span>${clean(b.uploader)}</span>${b.revision ? `<span>Commit</span><code>${clean(b.revision)}</code>` : ""}${b.version ? `<span class="versionextra">Version code</span><span class="versionextra">${b.version}</span>` : ""}</div>
 ${qa ? "" : `<div class="row dactions"><a href="${listPath}/${b.id}/edit">${icon("edit")}Edit</a>${action("pin", b.pin ? "Unpin" : "Pin", "pin", "", b.id)}${action("delete", "Delete", "trash", "danger push", b.id)}</div>`}</div></div></article>`;
      })
      .join("") ||
    `<div class="empty"><span class="tile">${icon("search")}</span><h2>No matching builds</h2><p class="muted">Try another title, branch or version code.</p>${action("clear", "Clear filters", "", "btn")}</div>`;
}
const line = (a, b, c) =>
  `<div class="between"><div><h3 class="txt">${clean(a)}</h3><small>${clean(b)}</small></div><div class="row">${c}</div></div>`;

const field = (label, inner, optional = false, full = false) =>
  `<label class="field ${full ? "full" : ""}"><span>${label}${optional ? " <small>(optional)</small>" : ""}</span>${inner}</label>`;
const pwd = (name, label, existing = false) =>
  field(
    label,
    `<div class="pass"><input type="password" name="${name}" required maxlength="256" ${existing ? "" : 'minlength="12"'} autocomplete="${existing ? "current" : "new"}-password">${square("reveal", "Show password", "eye", "")}</div>`,
  );
const username = field(
  "Username",
  '<input autocomplete="username" name="username" required minlength="2" maxlength="64" autocapitalize="none" spellcheck="false">',
);
const submit = (label) =>
  `<button type="submit" class="primary">${label}</button>`;
const originURL = document.body.dataset.origin;
const query = new URLSearchParams(location.search);
const exactPath = (id) => listPath + "?build=" + id;
const savedId = () => {
  try {
    return localStorage.getItem("delivery.upload." + (basePath ? basePath + "." : "") + user.id) || "";
  } catch {
    return "";
  }
};
const byId = (rows, id) => rows.find((x) => x.id === Number(id));
let user,
  qa,
  toastTimer,
  expanded,
  applications,
  apps,
  limits,
  builds,
  filter = {},
  page;

async function api(path, data, options = {}) {
  const headers = { "X-Delivery": "1", ...options.headers };
  let body = options.body;
  if (data !== undefined) {
    headers["Content-Type"] = "application/json";
    body = JSON.stringify(data);
  }
  const response = await fetch(basePath + "/api/" + path, {
    method: data === undefined ? "GET" : "POST",
    ...options,
    body,
    headers,
  });
  const value = await response.json().catch(() => null);
  if (!response.ok || !value) {
    if (response.status === 401 && user) location.reload();
    const error = new Error(
      value?.error || `Request failed (${response.status}).`,
    );
    error.status = response.status;
    throw error;
  }
  return value;
}

async function copy(text) {
  try {
    await navigator.clipboard.writeText(text);
    notify("Copied to clipboard");
  } catch {
    pop("Copy manually", `<code class="copyable">${clean(text)}</code>`);
  }
}
function errorIn(parent, error) {
  let box = parent.querySelector("[data-error]");
  if (!box) {
    box = document.createElement("p");
    box.className = "formerr full";
    box.dataset.error = "";
    box.setAttribute("role", "alert");
    parent.append(box);
  }
  box.textContent = error.message;
}
function form(id, html, label, onSubmit) {
  const target = document.getElementById(id);
  target.innerHTML = `<form class="stack">${html}<p data-error class="formerr" role="alert"></p>${submit(label)}</form>`;
  bindForm(target.firstElementChild, onSubmit);
}
function bindForm(el, send) {
  el.onsubmit = async (e) => {
    e.preventDefault();
    const button = el.querySelector("[type=submit]");
    if (button.disabled) return;
    button.disabled = true;
    const error = el.querySelector("[data-error]");
    if (error) error.textContent = "";
    try {
      await send(Object.fromEntries(new FormData(el)), button);
    } catch (err) {
      errorIn(el, err);
    } finally {
      button.disabled = false;
    }
  };
}
function dialogForm(title, html, label, onSubmit) {
  pop(title, '<div id="fields"></div>');
  form("fields", html, label, onSubmit);
  $("#fields input")?.focus();
}
function signIn({ state, secret }) {
  const setup = state === "first",
    enroll = state === "enroll";
  const title = {
    first: "Create the first Developer account",
    busy: "Setup in progress",
    login: "Sign in",
    verify: "Verify your account",
    enroll: "Set up your authenticator",
  }[state];
  $("#app").innerHTML =
    `<main class="wrap sign"><div class="signin"><div class="center">${logo}</div><section class="card panel stack"><h1>${title}</h1><div id="auth"></div></section></div></main>`;
  if (state === "busy") {
    $("#auth").innerHTML =
      '<p>Someone is setting up this instance. An unfinished setup expires after ten minutes.</p><br><a class="btn" href="">Check again</a>';
    return;
  }
  if (setup || state === "login") {
    const intro = setup
      ? '<p class="muted">You will manage users, CI tokens and settings. Use at least 12 characters for your password, then enroll an authenticator.</p>'
      : "";
    form(
      "auth",
      intro +
        username +
        pwd("password", "Password", !setup) +
        (setup ? pwd("confirm", "Confirm password") : ""),
      "Continue",
      async (data) => {
        await api("login", { ...data, setup });
        location.reload();
      },
    );
  } else {
    const instructions = enroll
      ? `<p class="muted">Scan this code with your authenticator app, then enter the six digits it shows.</p><div class="qr"><img src="${basePath}/api/enrollment.svg" alt="Authenticator enrollment QR code"></div><details><summary>Enter a setup key manually</summary><code class="copyable">${clean(secret)}</code></details>`
      : '<p class="muted">Enter the six-digit code from your authenticator app.</p>';
    form(
      "auth",
      instructions +
        field(
          "Verification code",
          '<input name="code" id="code" autocomplete="one-time-code" inputmode="numeric" pattern="[0-9]{6}" required maxlength="6">',
        ),
      "Verify",
      async (data) => {
        await api("verify", data);
        location.reload();
      },
    );
    $("#auth").insertAdjacentHTML(
      "beforeend",
      "<br>" + action("logout", "Back to sign in", "", "link"),
    );
    $("#code").focus();
  }
}

function showList() {
  const exact = query.get("build");
  const latest = query.has("latest");
  const target = latest
    ? builds.find(
        (b) =>
          String(b.appId) === query.get("app") &&
          b.branch === query.get("branch") &&
          b.type.toLowerCase() === query.get("type"),
      )
    : byId(builds, exact);
  expanded = target?.id;
  if (!latest && !exact) filter.app = byId(apps, query.get("app"))?.name;
  const missing = (exact !== null || latest) && !target;
  $("main").innerHTML =
    (missing
      ? '<p role="alert" class="notice">The requested build is unavailable. Other builds are listed below.</p>'
      : "") + list();
  renderList();
  if (!builds.length)
    $("#items").innerHTML =
      `<div class="empty">${icon("box")}<h2>No builds yet</h2>${qa ? "Builds will appear here after upload." : apps.length ? `<a class="link" href="${basePath}/upload">Upload the first build</a>` : `<a class="link" href="${basePath}/applications">Create an application to get started</a>`}</div>`;
  if (target) $("#b" + target.id).scrollIntoView({ block: "center" });
}
function timeLabel(ms) {
  const mins = Math.max(0, Math.floor((Date.now() - ms) / 60000));
  if (!mins) return "Just now";
  if (mins < 60) return mins + " min ago";
  if (mins < 1440) return Math.floor(mins / 60) + " hr ago";
  return new Date(ms).toLocaleDateString("en", {
    day: "numeric",
    month: "short",
    year: "numeric",
  });
}
async function init() {
  const session = await api("session");
  if (session.state !== "active") {
    signIn(session);
    return;
  }
  user = session.user;
  qa = user.role === "QA";
  const path = location.pathname.replace(/\/$/, "");
  const edit = path.startsWith(listPath + "/") && path.slice(listPath.length).match(/^\/(\d+)\/edit$/);
  page = edit ? "edit" : path.slice(basePath.length + 1);
  if (
    ![
      "builds",
      "account",
      "settings",
      "users",
      "applications",
      "edit",
      "upload",
    ].includes(page) ||
    (qa && !["builds", "account"].includes(page))
  )
    page = "builds";
  $("#app").innerHTML = mast(page) + '<main class="wrap"></main>';
  if (["builds", "upload", "edit"].includes(page)) {
    const data = await api("builds");
    apps = data.apps;
    applications = apps.map((a) => a.name);
    limits = data.limits;
    builds = data.builds.map((b) => ({
      ...b,
      type: b.type[0].toUpperCase() + b.type.slice(1),
      time: timeLabel(b.created),
      size: (b.bytes / 1e6).toFixed(1),
    }));
    if (page === "builds") showList();
    else await editor(edit?.[1]);
  } else await management(page);
  document.title = ($("main h1")?.textContent || "Builds") + " · App Delivery";
}
document.addEventListener("input", (e) => {
  if (e.target.id === "search") {
    filter.q = e.target.value;
    renderList();
  }
});
document.addEventListener("change", (e) => {
  if (e.target.matches(".tools select")) {
    filter[e.target.name] = e.target.value;
    renderList();
  }
});
document.addEventListener("keydown", (e) => {
  if (
    e.key === "/" &&
    $("#search") &&
    !modal.open &&
    !e.target.matches("input,select,textarea")
  ) {
    e.preventDefault();
    $("#search").focus();
  }
  if (e.key === "Escape") hideProfile();
});
function hideProfile() {
  const menu = $(".pop");
  if (menu) {
    menu.hidden = true;
    $("[data-do=profile]").setAttribute("aria-expanded", "false");
  }
}
modal.addEventListener("close", () => {
  modal.replaceChildren();
});
document.addEventListener("click", async (e) => {
  const button = e.target.closest("[data-do]");
  if (!e.target.closest(".profile")) hideProfile();
  if (!button) return;
  const { do: cmd, id } = button.dataset;
  const b = builds && byId(builds, id);
  try {
    switch (cmd) {
      case "profile": {
        const menu = $(".pop");
        menu.hidden = !menu.hidden;
        button.setAttribute("aria-expanded", String(!menu.hidden));
        break;
      }
      case "close":
        modal.close();
        break;
      case "reveal": {
        const input = button.previousElementSibling;
        input.type = input.type === "password" ? "text" : "password";
        button.title =
          input.type === "password" ? "Show password" : "Hide password";
        button.setAttribute("aria-label", button.title);
        break;
      }
      case "logout":
        await api("logout", {});
        location.assign(basePath + "/login");
        break;
      case "toggle":
        expanded = expanded === b.id ? null : b.id;
        renderList();
        $("#b" + id + " .summary").focus({ preventScroll: true });
        break;
      case "clear":
        filter = {};
        history.replaceState(null, "", listPath);
        showListAfterClear();
        break;
      case "pinned":
        filter.pin = !filter.pin;
        button.classList.toggle("selected", filter.pin);
        button.setAttribute("aria-pressed", String(filter.pin));
        renderList();
        break;
      case "download":
        location.assign(listPath + "/" + b.id + "/download");
        break;
      case "qr":
        pop(
          "Build #" + b.id,
          `<img width="100%" src="${basePath}/api/builds/${b.id}/qr" alt="QR code for this build"><p class="txt">${clean(b.title || b.branch)}</p><small>Sign in on your phone to download this file.</small>${action("copy", "Copy build link", "link", "btn", b.id)}`,
        );
        break;
      case "copy":
        await copy(originURL + exactPath(b.id));
        if (modal.open && modal.querySelector("img")) modal.close();
        break;
      case "latest":
        await copy(
          originURL +
            `${basePath}/apps/${b.appId}/latest?branch=${encodeURIComponent(b.branch)}&type=${b.type.toLowerCase()}`,
        );
        break;
      case "jira":
        window.open(b.jira, "_blank", "noopener,noreferrer");
        break;
      case "pin": {
        if (
          b.pin &&
          !confirm(
            "Unpin build #" +
              id +
              "? If it is outside the retention limit it will be deleted immediately.",
          )
        )
          return;
        const result = await api("builds/" + id, { pin: !b.pin });
        if (!result.retained) {
          location.assign(listPath);
          return;
        }
        b.pin = !b.pin;
        renderList();
        break;
      }
      case "delete":
        if (
          confirm(
            `Delete #${id} “${b.title || b.branch}” (${b.filename})? Its link will stop working. This cannot be undone.`,
          )
        ) {
          await api("builds/" + id, undefined, { method: "DELETE" });
          location.assign(listPath);
        }
        break;
      default:
        if (page === "upload" || page === "edit") await transferAction(cmd);
        else await manageAction(cmd, id);
    }
  } catch (err) {
    if (modal.open) errorIn(modal, err);
    else notify(err.message);
  }
});
function showListAfterClear() {
  $("main").innerHTML = list();
  renderList();
}
window.addEventListener("pageshow", (event) => {
  if (event.persisted) location.reload();
});
init().catch((e) => {
  errorIn($("#app"), e);
  $("#app").append(
    Object.assign(document.createElement("a"), {
      href: "",
      textContent: "Retry",
    }),
  );
});
