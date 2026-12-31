"use strict";

// Hash fixed-size blocks independently of network chunk settings to bound memory.
// This fingerprint checks a reselected file only, never whether a build is new.
async function fingerprint(file) {
  const block = 1048576;
  const digests = new Uint8Array(32 * Math.ceil(file.size / block));
  for (let i = 0; i < file.size; i += block) {
    const chunk = await file.slice(i, i + block).arrayBuffer();
    digests.set(
      new Uint8Array(await crypto.subtle.digest("SHA-256", chunk)),
      (32 * i) / block,
    );
  }
  const hash = await crypto.subtle.digest("SHA-256", digests);
  return Array.from(new Uint8Array(hash), (v) =>
    v.toString(16).padStart(2, "0"),
  ).join("");
}

let chosen,
  upload,
  controller,
  retryTimer,
  clockTimer,
  epoch = 0;
const uploadKey = () => "delivery.upload." + (basePath ? basePath + "." : "") + user.id;
const endpoint = () => "uploads/" + upload.id;
const chooseButton = () =>
  `<button class="drop" data-do="browse" type="button" style="width:100%"><span class="tile">${icon("up")}</span><span><span class="link">Choose a file</span><span class="desktop"> or drop it here</span></span><small>APK up to ${limits.apk} MB · ZIP up to ${limits.zip} MB</small></button>`;
const mb = (bytes) => (bytes / 1e6).toFixed(2) + " MB";

function chooseFile(file) {
  const ext = file?.name.split(".").pop().toLowerCase();
  let message = "";
  if (file && (!file.size || !/\.(apk|zip)$/i.test(file.name)))
    message = "Choose a nonempty APK or ZIP.";
  else if (file && file.size > limits[ext] * 1e6)
    message = `${ext.toUpperCase()} files must be ${limits[ext]} MB or smaller.`;
  chosen = message ? null : file;
  $("#sizeError").textContent = message;
  $("#drop").innerHTML = chosen
    ? `<div class="between picked"><div class="txt"><b>${clean(chosen.name)}</b><p>${mb(chosen.size)}</p></div>${square("removefile", "Remove file", "x", "")}</div>`
    : chooseButton();
  $("#file").value = "";
}
function uploadShell(html) {
  $("main").innerHTML =
    `<div class="narrow">${back}${slab("Upload build")}${html}</div>`;
}
async function editor(id) {
  const b = byId(builds, id);
  if (id && !b) {
    $("main").innerHTML = back + "<p>Build unavailable.</p>";
    return;
  }
  const prior = savedId();
  if (!id && prior && /^[a-zA-Z0-9_-]{43}$/.test(prior)) {
    try {
      upload = await api("uploads/" + prior);
      if (upload.buildId) return complete();
      showTransfer();
      progress("Paused");
    } catch (e) {
      if ([410, 404].includes(e.status)) return expired(prior);
      throw e;
    }
    return;
  }
  if (!apps.length) {
    uploadShell(
      `<section class="card panel stack"><p>Create an application first.</p><a class="primary" href="${basePath}/applications">Applications</a></section>`,
    );
    return;
  }
  const pick = `<div class="full"><input id="file" type="file" accept=".apk,.zip" hidden><div id="drop">${chooseButton()}</div><p class="formerr" id="sizeError" role="alert"></p></div>`;
  $("main").innerHTML =
    `<div class="narrow">${back}${slab(b ? "Edit build" : "Upload build", b ? "#" + b.id : "")}
  <form class="card panel formgrid" id="editor">
   ${b ? `<div class="row full">${icon("file")}<b class="txt">${clean(b.filename)}</b><small>${clean(b.app)} · ${mb(b.bytes)}</small></div>` : pick + field("Application", select("app", applications, applications[0]))}
   ${field("Build type", select("buildType", types, b?.type || "Stage"))}
   ${field("Branch", `<input required maxlength="255" name="branch" placeholder="e.g. feature/offline" value="${clean(b?.branch)}">`)}
   ${b ? "" : field("Version code", '<input type="number" min="1" max="2147483647" name="versionCode" placeholder="e.g. 245" inputmode="numeric">', true)}
   ${field("Title", `<input name="title" maxlength="255" placeholder="Use the branch name" value="${clean(b?.title)}">`, true, true)}
   ${field("Description", `<textarea name="description" maxlength="8000" placeholder="What changed or what to test">${clean(b?.note)}</textarea>`, true, true)}
   ${field("Jira link", `<input type="url" name="jiraLink" pattern="https://.+" maxlength="2048" placeholder="https://…" value="${clean(b?.jira)}">`, true, true)}
   <p data-error class="full formerr" role="alert"></p>
   <div class="full between sep"><small>${b ? "" : limits.chunk + " MiB chunks · Resume within 2 hours of progress"}</small><div class="row"><a href="${listPath}" class="btn">Cancel</a>${submit(b ? "Save changes" : "Upload build")}</div></div>
  </form></div>`;
  if (!b) {
    const drop = $("#drop");
    $("#file").onchange = (e) => chooseFile(e.target.files[0]);
    drop.ondragover = (e) => {
      e.preventDefault();
      drop.querySelector("button")?.classList.add("drag");
    };
    drop.ondragleave = () =>
      drop.querySelector("button")?.classList.remove("drag");
    drop.ondrop = (e) => {
      e.preventDefault();
      chooseFile(e.dataTransfer.files[0]);
    };
  }
  bindForm($("#editor"), async (data, button) => {
    if (b) {
      if (
        (b.branch !== data.branch.trim() || b.type !== data.buildType) &&
        !confirm(
          "Moving this build applies retention immediately. Older unpinned builds, including this one, may be deleted. Continue?",
        )
      )
        return;
      const res = await api("builds/" + id, data);
      if (!res.retained)
        alert("This build was outside the retention limit and was removed.");
      location.assign(res.retained ? exactPath(id) : listPath);
      return;
    }
    if (!chosen) throw Error("Choose a file first.");
    if (savedId())
      throw Error("An upload is already in progress. Reload to resume it.");
    if (!globalThis.crypto?.subtle)
      throw Error("Use HTTPS or localhost for resumable uploads.");
    const file = chosen;
    data.application = apps.find((a) => a.name === data.app).id;
    delete data.app;
    try {
      button.textContent = "Checking file…";
      const digest = await fingerprint(file);
      if (file !== chosen) throw Error("File changed. Submit again.");
      upload = await api("uploads", {
        ...data,
        filename: file.name,
        fileSize: file.size,
        fingerprint: digest,
      });
      try {
        localStorage.setItem(uploadKey(), upload.id);
      } catch {
        notify("Storage unavailable. Keep this tab open.");
      }
      chosen = file;
      showTransfer();
      runTransfer();
    } finally {
      button.textContent = "Upload build";
    }
  });
}
function showTransfer() {
  uploadShell(`<section class="card panel stack"><div class="row"><span class="tile">${icon("file")}</span><div style="min-width:0;flex:1"><h3 class="txt">${clean(upload.filename)}</h3><small>${mb(upload.size)} · ${upload.chunkSize / 1048576} MiB chunks</small></div>${badge(types.find((t) => t.toLowerCase() === upload.buildType))}</div>
 <div id="progress" class="transfer stack"><div class="between"><b id="state" role="status"></b><b id="percent"></b></div>
 <progress aria-label="Saved bytes"></progress><small id="offset"></small><small id="deadline"></small>
 <input type="file" hidden id="original" accept=".apk,.zip"><div class="row" id="buttons"></div><p class="formerr" data-error role="alert"></p></div></section>`);
  $("#original").onchange = async (e) => {
    const file = e.target.files[0];
    e.target.value = "";
    if (!file) return;
    const marker = epoch;
    progress("Checking file");
    try {
      if (
        file.size !== upload.size ||
        (await fingerprint(file)) !== upload.fingerprint
      )
        throw Error(
          "File does not match. Choose the original file to continue.",
        );
      if (marker !== epoch) return;
      chosen = file;
      runTransfer();
    } catch (err) {
      if (marker === epoch) {
        progress("Paused");
        errorIn($("#progress"), err);
      }
    }
  };
}
function forget(id) {
  if (savedId() === id) localStorage.removeItem(uploadKey());
}
function expired(id) {
  stop();
  forget(id);
  uploadShell(
    `<div class="card panel stack"><h2>Upload expired or unavailable</h2><p>Temporary uploads expire after two hours without saved progress. Check Builds before starting over.</p><a href="${basePath}/upload" class="primary">Start over</a></div>`,
  );
}
function complete() {
  stop();
  forget(upload.id);
  location.replace(exactPath(upload.buildId));
}
function progress(state, seconds) {
  const running = state === "Uploading";
  const retry = state === "Disconnected";
  $("#progress").classList.toggle("warn", retry);
  $("#state").textContent = state;
  $("#percent").textContent =
    Math.floor((upload.offset / upload.size) * 100) + "%";
  $("progress").max = upload.size;
  $("progress").value = upload.offset;
  $("#offset").textContent =
    mb(upload.offset) + " of " + mb(upload.size) + " saved";
  $("#buttons").innerHTML =
    (running
      ? action("pause", "Pause", "pause")
      : state === "Checking file"
        ? ""
        : action(
            "resume",
            !chosen ? "Reselect original file" : retry ? "Retry now" : "Resume",
            "play",
            "primary",
          )) + action("cancel", "Cancel upload", "", "btn danger");
  clearInterval(clockTimer);
  const next = seconds ? Date.now() + seconds * 1000 : 0;
  function clock() {
    const remaining = Math.max(
      0,
      Math.ceil((upload.expires - Date.now()) / 60000),
    );
    $("#deadline").textContent = next
      ? `Retrying in ${Math.max(0, Math.ceil((next - Date.now()) / 1000))} seconds`
      : running
        ? "Unfinished uploads expire after two hours without progress."
        : remaining
          ? `About ${remaining} min left to resume.`
          : "Checking expiry…";
    if (!running && !remaining && !next && state !== "Checking file") {
      clearInterval(clockTimer);
      const marker = epoch;
      api(endpoint())
        .then((result) => {
          if (marker !== epoch) return;
          upload = result;
          if (result.buildId) complete();
          else
            $("#deadline").textContent =
              "Resume to confirm the latest saved progress.";
        })
        .catch((e) => {
          if (marker === epoch && [404, 410].includes(e.status))
            expired(upload.id);
        });
    }
  }
  clockTimer = setInterval(clock, 1000);
  clock();
}
function stop() {
  epoch++;
  clearInterval(clockTimer);
  clearTimeout(retryTimer);
  controller?.abort();
}
async function runTransfer(attempt = 0) {
  stop();
  const marker = epoch;
  controller = new AbortController();
  const { signal } = controller;
  $("#progress [data-error]").textContent = "";
  progress("Uploading");
  try {
    // Always reconcile after an interruption. The server may have committed a
    // whole chunk even if the browser never received the acknowledgement.
    let current = await api(endpoint(), undefined, { signal });
    while (marker === epoch) {
      upload = current;
      if (upload.buildId) return complete();
      progress("Uploading");
      const body = chosen.slice(
        upload.offset,
        Math.min(upload.size, upload.offset + upload.chunkSize),
      );
      current = await api(endpoint(), undefined, {
        method: "PATCH",
        signal,
        body,
        headers: {
          "Upload-Offset": String(upload.offset),
          "Content-Type": "application/octet-stream",
        },
      });
      attempt = 0;
    }
  } catch (e) {
    if (marker !== epoch) return;
    if ([404, 410].includes(e.status)) return expired(upload.id);
    const wait = [1, 2, 5, 10, 30][attempt];
    if (!e.status || e.status >= 500 || [408, 409, 429].includes(e.status)) {
      progress("Disconnected", wait);
      if (wait) {
        retryTimer = setTimeout(() => runTransfer(attempt + 1), wait * 1000);
        return;
      }
    } else progress("Paused");
    errorIn($("#progress"), e);
  }
}
async function transferAction(cmd) {
  switch (cmd) {
    case "browse":
      $("#file").click();
      break;
    case "removefile":
      chooseFile(null);
      break;
    case "pause":
      stop();
      progress("Paused");
      break;
    case "resume":
      if (chosen) runTransfer();
      else $("#original").click();
      break;
    case "cancel":
      if (!confirm("Cancel this upload and discard all temporary progress?"))
        return;
      stop();
      progress("Paused");
      try {
        const result = await api(endpoint(), undefined, { method: "DELETE" });
        if (result.buildId) {
          upload = result;
          return complete();
        }
      } catch (e) {
        if (![404, 410].includes(e.status)) throw e;
      }
      forget(upload.id);
      location.replace(basePath + "/upload");
  }
}
