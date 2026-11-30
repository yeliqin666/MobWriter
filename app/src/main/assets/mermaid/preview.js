"use strict";

let generation = 0;
let queue = Promise.resolve();
window.mobwriterResult = null;

window.mobwriterRender = (source, dark, maxWidth, density) => {
    const current = ++generation;
    window.mobwriterResult = null;
    queue = queue.then(async () => {
        if (current !== generation) return;
        try {
            const png = await render(source, dark, maxWidth, density);
            if (current === generation) window.mobwriterResult = { png };
        } catch (error) {
            if (current === generation) {
                window.mobwriterResult = { error: String(error?.message ?? error).slice(0, 280) };
            }
        }
    });
};

async function render(source, dark, maxWidth, density) {
    mermaid.initialize({
        startOnLoad: false,
        securityLevel: "strict",
        htmlLabels: false,
        maxTextSize: 12000,
        maxEdges: 250,
        suppressErrorRendering: true,
        secure: ["secure", "securityLevel", "startOnLoad", "htmlLabels", "maxTextSize", "maxEdges", "suppressErrorRendering"],
        theme: dark ? "dark" : "default",
        fontFamily: "sans-serif",
    });
    const { svg } = await mermaid.render("mobwriter-diagram", source);
    const document = new DOMParser().parseFromString(svg, "image/svg+xml");
    const root = document.documentElement;
    const [x, y, width, height] = (root.getAttribute("viewBox") ?? "").trim().split(/\s+/).map(Number);
    if (root.localName !== "svg" || !(width > 0) || !(height > 0)) {
        throw new Error("图表尺寸无效");
    }
    const scale = Math.min(density, maxWidth / width, 2048 / height, Math.sqrt(2200000 / (width * height)));
    const canvas = window.document.createElement("canvas");
    canvas.width = Math.max(1, Math.round(width * scale));
    canvas.height = Math.max(1, Math.round(height * scale));
    root.setAttribute("width", canvas.width);
    root.setAttribute("height", canvas.height);
    root.setAttribute("viewBox", `${x} ${y} ${width} ${height}`);
    root.style.removeProperty("max-width");

    const blob = new Blob([new XMLSerializer().serializeToString(root)], { type: "image/svg+xml;charset=utf-8" });
    const url = URL.createObjectURL(blob);
    try {
        const image = new Image();
        image.src = url;
        await image.decode();
        canvas.getContext("2d").drawImage(image, 0, 0);
        return canvas.toDataURL("image/png").split(",")[1];
    } finally {
        URL.revokeObjectURL(url);
    }
}
