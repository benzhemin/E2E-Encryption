package com.example.crypto.controller;

import com.example.crypto.dto.PhotoUploadResponse;
import com.example.crypto.service.PhotoUploadService;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.Base64;
import java.util.Map;

@RestController
@RequestMapping("/api/photos")
public class PhotoUploadController {

    private final PhotoUploadService photoUploadService;
    private final ObjectMapper objectMapper;

    public PhotoUploadController(PhotoUploadService photoUploadService, ObjectMapper objectMapper) {
        this.photoUploadService = photoUploadService;
        this.objectMapper = objectMapper;
    }

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<PhotoUploadResponse> uploadPhoto(
            @RequestParam("sessionId") String sessionId,
            @RequestParam("clientPublicKey") String clientPublicKeyJson,
            @RequestParam("iv") String ivBase64,
            @RequestParam("encryptedPhoto") MultipartFile encryptedPhoto) throws IOException {

        Map<String, Object> clientPublicKeyJwk = objectMapper.readValue(
                clientPublicKeyJson, new TypeReference<>() {});
        byte[] iv = Base64.getDecoder().decode(ivBase64);
        byte[] ciphertext = encryptedPhoto.getBytes();

        String photoId = photoUploadService.processUpload(sessionId, clientPublicKeyJwk, iv, ciphertext);

        return ResponseEntity.ok(new PhotoUploadResponse(photoId, "encrypted"));
    }
}
