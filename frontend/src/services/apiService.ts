interface SessionResponse {
  sessionId: string;
  serverPublicKey: {
    kty: string;
    crv: string;
    x: string;
    y: string;
  };
}

interface UploadResponse {
  photoId: string;
  status: string;
}

export async function createSession(): Promise<SessionResponse> {
  const res = await fetch('/api/crypto/sessions', { method: 'POST' });
  if (!res.ok) {
    const err = await res.json().catch(() => null);
    throw new Error(err?.message ?? `Session creation failed (${res.status})`);
  }
  return res.json();
}

export async function uploadEncryptedPhoto(
  sessionId: string,
  clientPublicKey: JsonWebKey,
  iv: string,
  ciphertext: Uint8Array
): Promise<UploadResponse> {
  const formData = new FormData();
  formData.append('sessionId', sessionId);
  formData.append('clientPublicKey', JSON.stringify(clientPublicKey));
  formData.append('iv', iv);
  formData.append('encryptedPhoto', new Blob([ciphertext], { type: 'application/octet-stream' }), 'photo.enc');

  const res = await fetch('/api/photos', { method: 'POST', body: formData });
  if (!res.ok) {
    const err = await res.json().catch(() => null);
    throw new Error(err?.message ?? `Upload failed (${res.status})`);
  }
  return res.json();
}
