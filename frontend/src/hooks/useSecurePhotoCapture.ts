import { useState, useCallback } from 'react';
import { createSession, uploadEncryptedPhoto } from '../services/apiService';
import { encryptForUpload } from '../services/cryptoService';

export type CaptureStatus = 'idle' | 'encrypting' | 'uploading' | 'success' | 'error';

interface SecurePhotoCaptureResult {
  status: CaptureStatus;
  photoId: string | null;
  error: string | null;
  captureAndUpload: (photoDataUrl: string) => Promise<void>;
}

export function useSecurePhotoCapture(): SecurePhotoCaptureResult {
  const [status, setStatus] = useState<CaptureStatus>('idle');
  const [photoId, setPhotoId] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);

  const captureAndUpload = useCallback(async (photoDataUrl: string) => {
    try {
      setStatus('encrypting');
      setError(null);
      setPhotoId(null);

      // Convert data URL to binary
      const response = await fetch(photoDataUrl);
      const photoBlob = await response.blob();
      const photoBytes = new Uint8Array(await photoBlob.arrayBuffer());

      // Create ECDH session
      const session = await createSession();

      // Encrypt photo with ECDH-derived key
      const encrypted = await encryptForUpload(
        session.serverPublicKey,
        session.sessionId,
        photoBytes
      );

      // Upload
      setStatus('uploading');
      const result = await uploadEncryptedPhoto(
        session.sessionId,
        encrypted.clientPublicKey,
        encrypted.iv,
        encrypted.ciphertext
      );

      setPhotoId(result.photoId);
      setStatus('success');
    } catch (err) {
      setError(err instanceof Error ? err.message : 'Unknown error');
      setStatus('error');
    }
  }, []);

  return { status, photoId, error, captureAndUpload };
}
