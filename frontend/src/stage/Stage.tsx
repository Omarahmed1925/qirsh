import { Canvas, useFrame, useThree } from '@react-three/fiber';
import { useEffect, useLayoutEffect, useMemo, useRef } from 'react';
import * as THREE from 'three';
import { CARD, Print, cardBody, cardFace, coin, drawBack, drawFront, holeRim, type BackEntry, type Ink } from './print';

/** Something that happened to the money. Each one plays once. */
export type StageEvent = { id: number } & ({ type: 'top-up' } | { type: 'send'; toEmail: string } | { type: 'welcome' });

export interface StageProps {
  email: string;
  walletId: number | null;
  entries: BackEntry[];
  flipped: boolean;
  onFlip: () => void;
  event: StageEvent | null;
  still: boolean; // reduced motion
}

const OURS = { body: '#2636a6', ink: { strong: '#f1f3ff', soft: '#c3caff', line: 'rgba(170,182,255,0.30)' } };
const THEIRS = { body: '#f08fa6', ink: { strong: '#3a0f20', soft: '#5d1f36', line: 'rgba(120,24,60,0.26)' } };
const BRASS = { color: '#f0bd5a', metalness: 1, roughness: 0.3, envMapIntensity: 2.2 };

/** Distance to the wall that catches the shadows. More than half a card, or a turning card would cut into it. */
const WALL = CARD.width / 2 + 0.1;

const REST = { x: -0.13, y: -0.34, z: 0.05 };
const smooth = (t: number, from: number, to: number) => THREE.MathUtils.smootherstep(t, from, to);
const near = (a: number, b: number) => Math.abs(a - b) < 0.0004;

/** Soft boxes around the scene, so the metal and the varnish have something to reflect. */
function Studio() {
  const { gl, scene, invalidate } = useThree();
  useLayoutEffect(() => {
    const room = new THREE.Scene();
    room.background = new THREE.Color('#2a2d3d');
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

function useCardGeometry() {
  return useMemo(
    () => ({ body: cardBody(), front: cardFace(CARD.holeX), back: cardFace(-CARD.holeX), rim: holeRim() }), []);
}

function Card({ look, front, back, geometry, ref }: {
  look: { body: string; ink: Ink };
  front: Print;
  back: Print;
  geometry: ReturnType<typeof useCardGeometry>;
  ref: React.Ref<THREE.Group>;
}) {
  const z = CARD.depth / 2 + 0.0015;
  return (
    <group ref={ref}>
      <mesh geometry={geometry.body} castShadow>
        <meshPhysicalMaterial color={look.body} roughness={0.42} metalness={0.15} clearcoat={0.7} clearcoatRoughness={0.22} />
      </mesh>
      <mesh geometry={geometry.front} position-z={z}>
        <meshStandardMaterial map={front.texture} transparent roughness={0.6} />
      </mesh>
      <mesh geometry={geometry.back} position-z={-z} rotation-y={Math.PI}>
        <meshStandardMaterial map={back.texture} transparent roughness={0.6} />
      </mesh>
      <mesh geometry={geometry.rim} position={[CARD.holeX, CARD.holeY, 0]} castShadow>
        <meshStandardMaterial {...BRASS} />
      </mesh>
    </group>
  );
}

function Scene({ email, walletId, entries, flipped, onFlip, event, still }: StageProps) {
  const { camera, size, invalidate, gl } = useThree();
  const ours = useRef<THREE.Group>(null!);
  const theirs = useRef<THREE.Group>(null!);
  const money = useRef<THREE.Mesh>(null!);
  const geometry = useCardGeometry();
  const coinGeometry = useMemo(coin, []);
  const prints = useMemo(() => ({ front: new Print(), back: new Print(), theirs: new Print(), blank: new Print() }), []);

  // Everything that moves. Kept out of React state, because it changes on every frame.
  const m = useRef({
    pointer: { x: 0, y: 0 },
    halfTurns: 0,
    rx: REST.x, ry: REST.y - Math.PI * 2, lift: still ? 0 : 3.2,
    kick: 0,
    playing: null as StageEvent | null,
    t: 0,
    landed: false,
  }).current;

  // Fit two cards' worth of space on a wide stage and one card on a narrow one.
  useLayoutEffect(() => {
    const cam = camera as THREE.PerspectiveCamera;
    const unit = 2 * Math.tan(THREE.MathUtils.degToRad(cam.fov / 2));
    cam.position.z = Math.max(3.5 / unit, 4.5 / (unit * (size.width / size.height)));
    cam.updateProjectionMatrix();
    invalidate();
  }, [camera, size, invalidate]);

  useEffect(() => {
    let current = true;
    const paint = () => {
      if (!current) return;
      prints.front.draw((ctx) => drawFront(ctx, OURS.ink, email, walletId));
      prints.back.draw((ctx) => drawBack(ctx, OURS.ink, entries));
      invalidate();
    };
    paint();
    // Draw again once the real typeface has arrived.
    document.fonts.load("600 90px 'Archivo Variable'").then(paint, () => {});
    return () => { current = false; };
  }, [prints, email, walletId, entries, invalidate]);

  // Count half turns instead of toggling, so the card always keeps turning the same way.
  useEffect(() => {
    if ((m.halfTurns % 2 === 1) !== flipped) m.halfTurns += 1;
    invalidate();
  }, [m, flipped, invalidate]);

  useEffect(() => {
    if (!event) return;
    if (event.type === 'send') prints.theirs.draw((ctx) => drawFront(ctx, THEIRS.ink, event.toEmail, null));
    if (still) return;
    if (event.type === 'welcome') m.halfTurns += 2;
    else Object.assign(m, { playing: event, t: 0, landed: false });
    invalidate();
  }, [m, prints, event, still, invalidate]);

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
    return () => window.removeEventListener('pointermove', move);
  }, [m, gl, still, invalidate]);

  const at = useMemo(() => ({ from: new THREE.Vector3(), to: new THREE.Vector3() }), []);

  useFrame((_, delta) => {
    const dt = Math.min(delta, 1 / 30);
    const card = ours.current;
    const other = theirs.current;
    const chip = money.current;
    const wide = size.width / size.height > 1.05;

    if (m.playing) m.t += dt;
    const t = m.t;
    const sending = m.playing?.type === 'send';

    // How far the two cards are apart: 0 is ours alone, 1 is side by side.
    const pair = sending ? smooth(t, 0, 0.6) - smooth(t, 2.5, 3.1) : 0;
    const scale = 1 - pair * (wide ? 0.44 : 0.48);

    const targetX = REST.x + (still ? 0 : m.pointer.y * 0.2) * (1 - pair);
    const targetY = THREE.MathUtils.lerp(REST.y + (still ? 0 : m.pointer.x * 0.32), 0.3, pair) + m.halfTurns * Math.PI;
    const ease = still ? 1 : 1 - Math.exp(-5.5 * dt);
    m.rx += (targetX - m.rx) * ease;
    m.ry += (targetY - m.ry) * ease;
    m.lift += (0 - m.lift) * ease;
    m.kick *= Math.exp(-7 * dt);

    card.scale.setScalar(scale);
    card.position.set(pair * (wide ? -1.12 : -0.28), pair * (wide ? 0.2 : 0.68) + m.lift - Math.abs(m.kick) * 0.4, 0);
    card.rotation.set(m.rx + (sending ? 0 : m.kick), m.ry, REST.z);

    other.visible = pair > 0.001;
    other.scale.setScalar(scale);
    other.position.set(THREE.MathUtils.lerp(wide ? 4.6 : 0.28, wide ? 1.12 : 0.28, pair),
      THREE.MathUtils.lerp(wide ? -0.8 : -3.4, wide ? -0.2 : -0.68, pair) - (sending ? m.kick * 0.4 : 0), 0);
    other.rotation.set(REST.x + (sending ? m.kick : 0), -0.3, -REST.z);

    chip.visible = false;
    if (m.playing) {
      card.updateMatrixWorld();
      other.updateMatrixWorld();
      chip.visible = true;
      let landsAt: number;
      let endsAt: number;
      if (sending) {
        // Out of our hole, over in an arc, and into theirs.
        card.localToWorld(at.from.set(CARD.holeX, CARD.holeY, 0));
        other.localToWorld(at.to.set(CARD.holeX, CARD.holeY, 0));
        const travel = smooth(t, 0.75, 1.7);
        chip.position.lerpVectors(at.from, at.to, travel);
        chip.position.z += Math.sin(Math.PI * smooth(t, 0.55, 1.9)) * 0.95;
        chip.position.y += Math.sin(Math.PI * travel) * 0.5;
        chip.rotation.set(0.1 + travel * Math.PI * 2, smooth(t, 0.55, 1.9) * Math.PI * 2 - 0.3, 0);
        // It grows towards you on the way and is back to size when it reaches the other hole.
        chip.scale.setScalar(scale * smooth(t, 0.4, 0.6) * (1 + Math.sin(Math.PI * smooth(t, 0.55, 1.9)) * 1.1));
        landsAt = 1.85;
        endsAt = 3.15;
      } else {
        // Falls in from the front, goes through the hole, and is gone behind the card.
        card.localToWorld(at.to.set(CARD.holeX, CARD.holeY, 0));
        const fall = smooth(t, 0, 0.75);
        const through = smooth(t, 0.7, 1.05);
        chip.position.set(at.to.x, at.to.y + (1 - fall) * 2.4, at.to.z + (1 - fall) * 1.6 + 0.12 - through * 0.6);
        chip.rotation.set((1 - fall) * 7, card.rotation.y - m.halfTurns * Math.PI, 0);
        chip.scale.setScalar((1 + (1 - fall) * 0.9) * (1 - smooth(t, 0.95, 1.1)));
        landsAt = 0.74;
        endsAt = 1.3;
      }
      if (!m.landed && t >= landsAt) {
        m.landed = true;
        m.kick = 0.2;
      }
      if (t >= endsAt) m.playing = null;
    }

    // Draw another frame only while something is still moving. A resting card costs nothing.
    const settled = near(m.rx, targetX) && near(m.ry, targetY) && near(m.lift, 0) && near(m.kick, 0);
    if (m.playing || !settled) invalidate();
  });

  return (
    <>
      <Studio />
      <ambientLight intensity={0.35} />
      <directionalLight position={[-1.1, 1.9, 6]} intensity={2.1} castShadow shadow-mapSize={[2048, 2048]} shadow-radius={12}
        shadow-camera-left={-5} shadow-camera-right={5} shadow-camera-top={4} shadow-camera-bottom={-4} />
      <group
        onClick={(e) => { e.stopPropagation(); onFlip(); }}
        onPointerOver={() => { gl.domElement.style.cursor = 'pointer'; }}
        onPointerOut={() => { gl.domElement.style.cursor = ''; }}
      >
        <Card ref={ours} look={OURS} front={prints.front} back={prints.back} geometry={geometry} />
      </group>
      <Card ref={theirs} look={THEIRS} front={prints.theirs} back={prints.blank} geometry={geometry} />
      <mesh ref={money} geometry={coinGeometry} castShadow visible={false}>
        {/* Less metallic than the rims, so it stays bright when it has nothing to reflect. */}
        <meshStandardMaterial {...BRASS} metalness={0.55} roughness={0.38} />
      </mesh>
      {/* The wall the card floats in front of. It shows nothing but their shadows. */}
      <mesh position-z={-WALL} receiveShadow>
        <planeGeometry args={[30, 20]} />
        <shadowMaterial opacity={0.22} color="#141a3c" />
      </mesh>
    </>
  );
}

export default function Stage(props: StageProps) {
  return (
    <Canvas
      frameloop="demand"
      dpr={[1, 2]}
      shadows="percentage"
      camera={{ fov: 26, position: [0, 0, 9], near: 2, far: 40 }}
      // Keeps the inks saturated. The default film curve washes the blue out.
      gl={{ antialias: true, alpha: true, toneMapping: THREE.NeutralToneMapping }}
      aria-hidden="true"
    >
      <Scene {...props} />
    </Canvas>
  );
}
