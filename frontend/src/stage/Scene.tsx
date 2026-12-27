import { Canvas, useFrame, useThree } from '@react-three/fiber';
import { use, useEffect, useLayoutEffect, useMemo, useRef } from 'react';
import * as THREE from 'three';
import backArt from './coin-back.svg';
import frontArt from './coin-front.svg';

interface Props {
  halfTurns: number;
  /** Goes up by one each time a coin falls in. */
  nods: number;
  still: boolean; // reduced motion
}

/** The coin's radius is 1. The canvas is this much larger, for the shadow: the same number as .coin-scene in app.css. */
const ROOM = 1.24;
const FOV = 22;
const DEPTH = 0.13;
/** Distance to the wall that catches the shadow. More than the radius, or a turning coin would cut into it. */
const WALL = 1.1;

const picture = (url: string) => new Promise<HTMLImageElement>((resolve, reject) => {
  const image = new Image();
  image.onload = () => resolve(image);
  image.onerror = () => reject(new Error(`${url} didn't load`));
  image.src = url;
});
let art: Promise<HTMLImageElement[]> | undefined;
/** Both faces. They are loaded once, when the first coin is drawn. */
const faces = () => (art ??= Promise.all([picture(frontArt), picture(backArt)]));

function texture(image: HTMLImageElement, pixels: number) {
  const canvas = document.createElement('canvas');
  canvas.width = canvas.height = pixels;
  canvas.getContext('2d')!.drawImage(image, 0, 0, pixels, pixels);
  const made = new THREE.CanvasTexture(canvas);
  made.colorSpace = THREE.SRGBColorSpace;
  made.anisotropy = 8;
  return made;
}

/** The edge, with the fine ridges of a real one. */
function ridges() {
  const geometry = new THREE.CylinderGeometry(1, 1, DEPTH, 320, 1, true);
  const position = geometry.getAttribute('position');
  for (let i = 0; i < position.count; i++) {
    const inwards = (i % 321) % 2 ? 0.992 : 1;
    position.setX(i, position.getX(i) * inwards);
    position.setZ(i, position.getZ(i) * inwards);
  }
  return geometry.rotateX(Math.PI / 2);
}

/** Soft boxes around the scene, so the metal has something to reflect. */
function Studio() {
  const { gl, scene, invalidate } = useThree();
  useLayoutEffect(() => {
    const room = new THREE.Scene();
    room.background = new THREE.Color('#50565c');
    const panel = (x: number, y: number, z: number, w: number, h: number, power: number) => {
      const material = new THREE.MeshBasicMaterial({ side: THREE.DoubleSide });
      material.color.setScalar(power);
      const mesh = new THREE.Mesh(new THREE.PlaneGeometry(w, h), material);
      mesh.position.set(x, y, z);
      mesh.lookAt(0, 0, 0);
      room.add(mesh);
    };
    panel(-5, 5, 5, 5, 3, 7);
    panel(6, 1, 4, 1.2, 7, 7);
    panel(0, -6, 3, 8, 1, 2.5);
    const generator = new THREE.PMREMGenerator(gl);
    const environment = generator.fromScene(room, 0.03);
    scene.environment = environment.texture;
    invalidate();
    return () => {
      scene.environment = null;
      environment.dispose();
      generator.dispose();
    };
  }, [gl, scene, invalidate]);
  return null;
}

/** A spring that never overshoots by much: it starts gently, and settles gently. */
function spring(s: { at: number; speed: number }, target: number, dt: number) {
  s.speed += ((target - s.at) * 34 - s.speed * 10.5) * dt;
  s.at += s.speed * dt;
  const settled = Math.abs(target - s.at) < 0.0005 && Math.abs(s.speed) < 0.002;
  if (settled) Object.assign(s, { at: target, speed: 0 });
  return settled;
}

function Pound({ halfTurns, nods, still }: Props) {
  const { gl, invalidate } = useThree();
  const [front, back] = use(faces()) as [HTMLImageElement, HTMLImageElement];
  const coin = useRef<THREE.Group>(null!);
  const parts = useMemo(() => {
    const pixels = gl.domElement.width > 1000 ? 2048 : 1024;
    return { front: texture(front, pixels), back: texture(back, pixels), edge: ridges() };
  }, [gl, front, back]);
  useEffect(() => () => { parts.front.dispose(); parts.back.dispose(); parts.edge.dispose(); }, [parts]);

  // Everything that moves. Kept out of React state, because it changes on every frame.
  const m = useRef({ pointer: { x: 0, y: 0 }, x: { at: 0, speed: 0 }, y: { at: 0, speed: 0 } }).current;

  useEffect(() => { invalidate(); }, [halfTurns, still, invalidate]);
  useEffect(() => {
    if (!nods) return;
    m.x.speed += 3.2;
    invalidate();
  }, [m, nods, invalidate]);

  useEffect(() => {
    if (still) return;
    const move = (e: PointerEvent) => {
      if (e.pointerType === 'touch') return;
      const box = gl.domElement.getBoundingClientRect();
      m.pointer.x = THREE.MathUtils.clamp(((e.clientX - box.left) / box.width) * 2 - 1, -1.2, 1.2);
      m.pointer.y = THREE.MathUtils.clamp(((e.clientY - box.top) / box.height) * 2 - 1, -1.2, 1.2);
      invalidate();
    };
    window.addEventListener('pointermove', move);
    return () => {
      window.removeEventListener('pointermove', move);
      m.pointer = { x: 0, y: 0 };
    };
  }, [m, gl, still, invalidate]);

  useFrame((_, delta) => {
    const x = m.pointer.y * 0.14;
    const y = m.pointer.x * 0.22 + halfTurns * Math.PI;
    let settled = true;
    if (still) {
      m.x.at = x;
      m.y.at = y;
    } else {
      const dt = Math.min(delta, 1 / 30);
      settled = [spring(m.x, x, dt), spring(m.y, y, dt)].every(Boolean);
    }
    // It rolls in with .coin-scene, like a wheel: as far as it has to go, divided by its radius.
    const canvas = gl.domElement.getBoundingClientRect();
    const place = gl.domElement.closest('.coin')!.getBoundingClientRect();
    const togo = (place.left + place.width / 2 - canvas.left - canvas.width / 2) / (place.width / 2);
    const rolling = Math.abs(togo) > 0.002;
    coin.current.rotation.set(m.x.at, m.y.at, rolling ? togo : 0);
    // Draw another frame only while something is still moving. A resting coin costs nothing.
    if (!settled || rolling) invalidate();
  });

  const face = { metalness: 0.2, roughness: 0.62, bumpScale: 1.4, envMapIntensity: 0.4 };
  return (
    <group ref={coin}>
      <mesh geometry={parts.edge} castShadow>
        <meshStandardMaterial color="#b4bbc1" metalness={0.5} roughness={0.5} flatShading />
      </mesh>
      <mesh position-z={DEPTH / 2} castShadow>
        <circleGeometry args={[0.992, 160]} />
        <meshStandardMaterial map={parts.front} bumpMap={parts.front} {...face} />
      </mesh>
      <mesh position-z={-DEPTH / 2} rotation-y={Math.PI} castShadow>
        <circleGeometry args={[0.992, 160]} />
        <meshStandardMaterial map={parts.back} bumpMap={parts.back} {...face} />
      </mesh>
    </group>
  );
}

export default function Scene(props: Props) {
  use(faces()); // Before the canvas is there, so the coin is never seen without its faces.
  return (
    <span className="coin-scene">
      <Canvas
        frameloop="demand"
        dpr={[1, 2]}
        shadows="percentage"
        camera={{ fov: FOV, position: [0, 0, ROOM / Math.tan(THREE.MathUtils.degToRad(FOV / 2))], near: 2, far: 20 }}
        gl={{ antialias: true, alpha: true, toneMapping: THREE.NeutralToneMapping }}
        aria-hidden="true"
      >
        <Studio />
        <ambientLight intensity={0.8} />
        <directionalLight position={[-1, 1.6, 6]} intensity={1.85} castShadow shadow-mapSize={[1024, 1024]} shadow-radius={8}
          shadow-camera-left={-1.8} shadow-camera-right={1.8} shadow-camera-top={1.8} shadow-camera-bottom={-1.8} />
        <Pound {...props} />
        {/* The wall the coin floats in front of. It shows nothing but the shadow. */}
        <mesh position-z={-WALL} receiveShadow>
          <planeGeometry args={[8, 8]} />
          <shadowMaterial opacity={0.34} color="#0b1a2b" />
        </mesh>
      </Canvas>
    </span>
  );
}
