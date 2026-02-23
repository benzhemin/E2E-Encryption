export interface EncryptionResult {
  iv: string;           // base64
  ciphertext: Uint8Array;
  clientPublicKey: JsonWebKey;
}

interface ServerPublicKey {
  kty: string;
  crv: string;
  x: string;
  y: string;
}

const HKDF_INFO = new TextEncoder().encode('photo-enc-v1');

export async function encryptForUpload(
  serverPublicKeyJwk: ServerPublicKey,
  sessionId: string,
  photoData: Uint8Array
): Promise<EncryptionResult> {
  // 1. Generate ephemeral ECDH key pair
  const clientKeyPair = await crypto.subtle.generateKey(
    { name: 'ECDH', namedCurve: 'P-256' },
    true,
    ['deriveBits']
  );

  // 2. Import server's public key
  const serverPublicKey = await crypto.subtle.importKey(
    'jwk',
    { ...serverPublicKeyJwk, key_ops: [] },
    { name: 'ECDH', namedCurve: 'P-256' },
    false,
    []
  );

  // 3. ECDH → shared secret bits
  const sharedBits = await crypto.subtle.deriveBits(
    { name: 'ECDH', public: serverPublicKey },
    clientKeyPair.privateKey,
    256
  );

  // 4. Import shared secret as HKDF key material
  const hkdfKey = await crypto.subtle.importKey(
    'raw',
    sharedBits,
    'HKDF',
    false,
    ['deriveKey']
  );

  // 5. HKDF → AES-256-GCM key (salt = sessionId, info = "photo-enc-v1")
  const salt = new TextEncoder().encode(sessionId);
  const aesKey = await crypto.subtle.deriveKey(
    { name: 'HKDF', hash: 'SHA-256', salt, info: HKDF_INFO },
    hkdfKey,
    { name: 'AES-GCM', length: 256 },
    false,
    ['encrypt']
  );

  // 6. Encrypt with AES-256-GCM
  const iv = crypto.getRandomValues(new Uint8Array(12));
  const ciphertext = await crypto.subtle.encrypt(
    { name: 'AES-GCM', iv },
    aesKey,
    photoData
  );

  // 7. Export client public key as JWK
  const clientPublicKey = await crypto.subtle.exportKey('jwk', clientKeyPair.publicKey);

  return {
    iv: uint8ToBase64(iv),
    ciphertext: new Uint8Array(ciphertext),
    clientPublicKey,
  };
}

function uint8ToBase64(bytes: Uint8Array): string {
  let binary = '';
  for (let i = 0; i < bytes.length; i++) {
    binary += String.fromCharCode(bytes[i]);
  }
  return btoa(binary);
}
