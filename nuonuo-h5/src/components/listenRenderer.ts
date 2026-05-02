import {
  AmbientLight, AnimationMixer, Box3, LoopOnce, Mesh, OrthographicCamera,
  Scene, Texture, Vector3, WebGLRenderer
} from 'three';
import { GLTFLoader } from 'three/examples/jsm/loaders/GLTFLoader.js';

export interface ListenController {
  listen(active: boolean): void;
  dispose(): void;
}

export async function createListenRenderer(canvas: HTMLCanvasElement, current: () => boolean) {
  const asset = await new GLTFLoader().loadAsync('/nuonuo-listen.glb');
  function releaseModel() {
    const textures = new Set<Texture>();
    asset.scene.traverse(object => {
      if (!(object instanceof Mesh)) return;
      object.geometry.dispose();
      for (const m of Array.isArray(object.material) ? object.material : [object.material]) {
        for (const v of Object.values(m)) if (v instanceof Texture) textures.add(v);
        m.dispose();
      }
    });
    for (const texture of textures) {
      texture.dispose();
      texture.image?.close?.();
    }
  }
  const clip = asset.animations.find(a => a.name === 'Listen');
  if (!current() || !clip) { releaseModel(); return null; }
  let renderer: WebGLRenderer;
  try {
    renderer = new WebGLRenderer({ canvas, alpha: true, antialias: true });
  } catch (error) { releaseModel(); throw error; }
  renderer.setPixelRatio(Math.min(devicePixelRatio, 2));
  const scene = new Scene();
  scene.add(asset.scene, new AmbientLight(0xffffff, 1));
  const bounds = new Box3().setFromObject(asset.scene);
  const center = bounds.getCenter(new Vector3());
  const size = bounds.getSize(new Vector3());
  const camera = new OrthographicCamera(-1, 1, 1, -1, .01, 30);
  camera.position.copy(center);
  camera.position.z += 6;
  camera.lookAt(center);
  function resize() {
    const {clientWidth: w, clientHeight: h} = canvas.parentElement!;
    if (!w || !h) return;
    const half = Math.max(size.y, size.x * h / w) * .53;
    camera.top = half; camera.bottom = -half;
    camera.right = half * w / h; camera.left = -camera.right;
    camera.updateProjectionMatrix();
    renderer.setSize(w, h, false);
    renderer.render(scene, camera);
  }
  const observer = new ResizeObserver(resize);
  observer.observe(canvas.parentElement!);
  resize();
  const mixer = new AnimationMixer(asset.scene);
  const action = mixer.clipAction(clip).setLoop(LoopOnce, 1);
  action.clampWhenFinished = true;
  let frame = 0, previous = 0, fadeStart = 0;
  canvas.dataset.pose = 'idle';
  function tick(now: number) {
    if (fadeStart) {
      const t = Math.min((now - fadeStart) / 220, 1);
      action.setEffectiveWeight(1 - t * t * (3 - 2 * t));
      if (t === 1) action.stop();
    }
    mixer.update(Math.max(0, now - previous) / 1000);
    previous = now;
    renderer.render(scene, camera);
    if (action.isRunning() || (fadeStart && action.enabled && action.weight > 0 && now - fadeStart < 220)) {
      frame = requestAnimationFrame(tick);
    } else {
      action.stop();
      mixer.update(0);
      renderer.render(scene, camera);
      canvas.dataset.pose = 'idle';
      frame = fadeStart = 0;
    }
  }
  return {
    listen(active: boolean) {
      if (active) {
        cancelAnimationFrame(frame);
        fadeStart = 0;
        action.reset().setEffectiveWeight(1).play();
        canvas.dataset.pose = 'listening';
        previous = performance.now();
        frame = requestAnimationFrame(tick);
      } else if (frame && !fadeStart) {
        action.paused = true;
        fadeStart = performance.now();
        canvas.dataset.pose = 'returning';
      }
    },
    dispose() {
      cancelAnimationFrame(frame);
      observer.disconnect();
      mixer.stopAllAction();
      mixer.uncacheRoot(asset.scene);
      releaseModel();
      renderer.dispose();
    }
  } satisfies ListenController;
}
