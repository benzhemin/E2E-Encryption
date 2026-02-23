import { useRef, useCallback } from 'react';
import Webcam from 'react-webcam';
import { useSecurePhotoCapture } from '../hooks/useSecurePhotoCapture';

const videoConstraints = {
  width: 640,
  height: 480,
  facingMode: 'user',
};

export default function PhotoCapture() {
  const webcamRef = useRef<Webcam>(null);
  const { status, photoId, error, captureAndUpload } = useSecurePhotoCapture();

  const handleCapture = useCallback(() => {
    const imageSrc = webcamRef.current?.getScreenshot();
    if (imageSrc) {
      captureAndUpload(imageSrc);
    }
  }, [captureAndUpload]);

  return (
    <div style={{ textAlign: 'center', padding: '2rem' }}>
      <h1>Secure Photo Capture</h1>
      <p style={{ color: '#666', marginBottom: '1rem' }}>
        Photos are encrypted in your browser using ECDH + AES-256-GCM before upload.
      </p>

      <Webcam
        ref={webcamRef}
        audio={false}
        screenshotFormat="image/jpeg"
        videoConstraints={videoConstraints}
        style={{ borderRadius: '8px', maxWidth: '100%' }}
      />

      <div style={{ marginTop: '1rem' }}>
        <button
          onClick={handleCapture}
          disabled={status === 'encrypting' || status === 'uploading'}
          style={{
            padding: '0.75rem 2rem',
            fontSize: '1.1rem',
            cursor: status === 'encrypting' || status === 'uploading' ? 'not-allowed' : 'pointer',
          }}
        >
          {status === 'encrypting' ? 'Encrypting...' :
           status === 'uploading' ? 'Uploading...' : 'Capture & Encrypt'}
        </button>
      </div>

      {status === 'success' && photoId && (
        <div style={{ marginTop: '1rem', color: 'green' }}>
          Photo uploaded successfully! ID: <code>{photoId}</code>
        </div>
      )}

      {status === 'error' && error && (
        <div style={{ marginTop: '1rem', color: 'red' }}>
          Error: {error}
        </div>
      )}
    </div>
  );
}
