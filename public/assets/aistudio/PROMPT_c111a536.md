Update the GrainCut Android app and its built-in MCP server. Do not break backward compatibility with any of the existing 33 MCP tools, project files, or saved projects. All colour grading, animation, effects, previews, and final export must work natively inside GrainCut through MCP; do not require an external ffmpeg/LUT workaround.

PRIORITY 0 — CRITICAL BUG FIXES

1. MCP networking and lifecycle
- The MCP endpoint is configured as http://127.0.0.1:8765/mcp but the updated app only listens on IPv6 [::1]:8765. Bind both 127.0.0.1 and ::1 on port 8765 (configurable), with the default endpoint actually reachable at 127.0.0.1.
- The app freezes/stops accepting MCP connections when it goes to the background, the screen turns off, or during export. Run the MCP server in a foreground service/background thread with a partial wakelock during exports. Do not block the main thread or the socket accept loop during rendering or export.
- Never lose an in-progress export because the UI is backgrounded. Export jobs must survive backgrounding and report status; if the app process restarts, either resume the job or mark it failed cleanly.
- Avoid multi-minute socket timeouts and full TCP backlogs. Keep the server responsive while an export runs.

2. Export correctness and job control
- Exports have broken timestamps and dimensions. Evidence from tests:
  * A 6 s, 60 fps project exported as 1920x1088 instead of 1920x1080, 360 frames, 21.78 s duration, with irregular timestamps (r_frame_rate=90000/1, avg_frame_rate=3240000/196033).
  * A 480p, 24 fps test exported as 864x480, 144 frames for a 6 s project, 17.03 s duration, r_frame_rate=90000/1.
- Fix the encoder/muxer so the output is exact:
  * 6.000 s project at 60 fps = exactly 360 frames, constant frame rate, PTS starting at 0 and stepping by 1/fps, no duplicate/stretched timing.
  * FHD_1080 must be exactly 1920x1080 (not 1920x1088); all presets must preserve the project aspect ratio and exact pixel dimensions.
  * H.264 High profile, yuv420p, BT.709 colour tags, +faststart (moov before mdat), correct level for 1080p60, no audio track unless the project has audio.
  * Add optional CRF/bitrate/quality settings.
- trigger_export currently returns ok before any file exists, with no job id, progress, output path, or error. Replace/augment it with an async export job API:
  * Start export -> returns jobId immediately.
  * Status tool/resource -> state (queued/rendering/finalizing/done/failed), progress %, frames rendered, output path, exact error message.
  * Cancel export; list exports; fetch latest export result.
  * Render from an atomic snapshot of the project so editing during export does not corrupt the render.
  * Use a unique filename and expose the exact final path.

3. Gradient colour stops are ignored
- set_gradient accepts a stops argument but silently ignores it. Verified: passing a 3-stop pink/gold/cyan gradient returned ok, yet the layer's stops in project state remained the old grayscale values.
- Implement colour stops for both layers and target "background":
  * stops: [{position: 0..1, color: "#RRGGBB"/"#AARRGGBB"}] plus supporting ARGB integers.
  * Preserve and render per-stop colours in SOLID/LINEAR/RADIAL/SWEEP modes.
  * Allow centre position, radius, angle, and sweep start/end angle.
  * Must work for both layers and the composition background.
- Reject or clearly error on unknown/malformed arguments. Do not return {ok:true} for parameters that were ignored.

4. Color Grade does not affect vector/vector-based compositions
- set_color_grade updates state values (exposure, contrast, highlights, shadows, saturation, temperature, tint, fade, grain, vignette, monochrome), but the vector renderer bypasses the colour matrix for shapes, gradients, strokes, and background. In tests, strong temperature/tint/saturation changes produced no visible colour shift; only grain/vignette changed.
- Apply the full colour grade to the final composite, including vector layers, background gradients, strokes, text, effects, and media. Temperature/tint must create real cool/warm shifts; monochrome must truly desaturate; fade must lift blacks; highlights/shadows must work.
- Add useful grading controls: lift/gamma/gain, vibrance, split toning (shadow tint / highlight tint), and optional LUT/preset import. Expose current values and a reset-to-neutral tool.

5. Effect-node graph bugs
- add_effect_node ignores the requested paramValue and uses the type default instead.
- Duplicate node types (for example two GLOW nodes) do not stack; only the first non-bypassed node of a type is used.
- Fix the node graph so every node stores and renders its own params, duplicate nodes stack in order, bypass/enabled is respected, connections are validated, and graph state exactly matches rendered output.
- Expose node param schema/defaults, not vague "Parameter X" descriptions.

PRIORITY 1 — COLOUR ANIMATION AND REAL COLOUR EFFECTS

6. Add true colour animation
- Make colours keyframable, not just gradient angle:
  * Animate gradient stop colours, colour-grade values (temperature/tint/saturation/exposure), and effect intensity/paramA/paramB over time.
  * Allow keyframes on any effect parameter and on colour values; interpolate colours smoothly in RGB/HSV and support easing.
  * Add a simple API to set a colour keyframe or palette animation without needing a separate keyframe per component.
- Currently effect parameters are static. I want animated colour movement, not only a static tint.

7. Improve colour and glow effects
- S_WARP_CHROMA is the most useful colour effect so far (creates visible cool/warm RGB separation) — keep it and add proper direction/angle, spread, per-channel gain, and palette controls.
- CHROMATIC_ABERRATION showed no visible RGB separation on vector shapes in my test. Make it work on vectors, with separation, angle, per-channel scale, and radial vs directional modes.
- DEEP_GLOW currently washes highlights toward white and has no colour control. Replace/upgrade it with a real multi-pass GPU bloom:
  * brightness threshold, radius, softness, intensity, exposure, colour tint, saturation, additive/screen blend, per-layer and master stacking.
  * Coloured glow must actually tint the halo (e.g. magenta/cyan/gold aura), not only add a white halo.
  * Allow multiple glow effects to stack without blowing out the whole frame.
- LIGHT_LEAK works but its palette is fixed warm/sepia. Add colour A/B selection, position, speed, size, blend, and opacity so I can animate teal/violet/amber leaks.
- Add more native colour effects/tools:
  * Duotone / tritone gradient map with editable colour stops.
  * Hue cycle / Colorama / palette map.
  * Coloured vignette / split-tone.
  * Bloom + halation with separate warm/cool tint.
  * S_GLITCH / glitch should be controllable and deterministic; optional RGB split.
- Add effect presets (Neon, Cyberpunk, Ember, Teal-Orange, Film, Chrome) as presets only, not replacements for editable parameters.

8. Motion FX improvements
- SHAKE, TWITCH, S_SHAKE, S_RAYS, S_WARP_CHROMA, LIGHT_LEAK and DEEP_GLOW all worked in my SD preview, so keep those working.
- Make SHAKE / S_SHAKE / TWITCH deterministic (seeded by layer/job/seed) so preview and final export match and renders are reproducible.
- Add optional seed, trigger rate, amplitude/frequency/roll ranges, falloff, and frame-rate-independent timing.
- TWITCH appeared only as occasional flashes/jumps at low intensity; expose explicit trigger timing/beat sync and flash amount, and prevent it from producing corrupted frames.
- Keep effect order editable per layer and on master; allow enabling/disabling without deleting.

PRIORITY 2 — EDITOR/API FEATURES I NEED

9. Layer styling and previews
- Add MCP tools to set per-layer fill/stroke colours and gradients, stroke width, dash, inner radius, and per-layer shadow colour/blur.
- Add text styling: font, size, colour/gradient, tracking, alignment, animated text colour.
- Add render_frame(timeMs, width) returning a PNG file path (or preview resource) for fast single-frame checks, plus optional contact-sheet preview. This avoids doing a full SD export just to check one frame.
- Add project save/load/duplicate/delete tools, project lock/version, and immediate atomic persistence after every mutating call. State already survived restart once — keep that behavior and make it crash-safe.

10. MCP API quality
- All tool schemas must have real descriptions, units, ranges, enums, and defaults; never just "Parameter X".
- Unknown arguments should return a clear validation error with isError:true; invalid enums/ranges must not silently fall back.
- Include resources: project/state, timeline/keyframes, nodes/graph, export/jobs, presets/effects.
- Document exact tool examples for creating a colour-animated glow sequence and exporting it.
- Keep it working with client config:
  {
    "mcpServers": {
      "graincut": { "url": "http://127.0.0.1:8765/mcp" }
    }
  }

ACCEPTANCE TESTS TO PASS

1. Fresh 6 s 60 fps 1920x1080 project, background gradient red→blue via colour stops, then export FHD 60:
   ffprobe must report 1920x1080, r_frame_rate=60/1, 360 frames, duration 6.000 s, CFR timestamps, yuv420p, BT.709, faststart.
2. set_color_grade with saturation=0 must desaturate vector shapes; temperature=-0.5 must visibly cool the entire frame; state and pixels must agree.
3. Add a magenta DEEP_GLOW on a vector layer and SHAKE on master; exported frames must show a visibly magenta bloom and measurable camera shake.
4. Animate a gradient from blue to magenta over 2 seconds; frames at 0.5 s, 1.0 s and 1.5 s must show different colours.
5. Start a full 1080p60 export, background the app/lock the screen, and keep the screen off for 2 minutes:
   export must complete, the job status API must report done with the exact path, and the MCP server must remain responsive.
6. Two GLOW nodes with different paramValue must both affect the render; parameter values must persist in state.
7. Passing an unknown argument to set_gradient must return a clear error, not ok:true.

Focus on reliability, correct colour/export output, and real animation controls. Do not add cosmetic UI features at the expense of these fixes.
