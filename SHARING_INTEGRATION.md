# 🚀 Intégration Partage Multi-Plateforme

## 📱 Frontend (index.html)

La page d'accueil inclut des boutons de partage pour :
- **Google Drive** : Upload direct via API Drive
- **Mega** : Génère lien de partage
- **Twitter/X** : Partage avec URL courte
- **Facebook** : Partage et engagement

---

## 🔧 Backend: Implémentations

### 1️⃣ Google Drive (OAuth2 + Drive API)

#### Installation Maven
```xml
<dependency>
    <groupId>com.google.api-client</groupId>
    <artifactId>google-api-client</artifactId>
    <version>1.35.2</version>
</dependency>
<dependency>
    <groupId>com.google.oauth-client</groupId>
    <artifactId>google-oauth-client-jetty</artifactId>
    <version>1.35.2</version>
</dependency>
<dependency>
    <groupId>com.google.apis</groupId>
    <artifactId>google-api-services-drive</artifactId>
    <version>v3-rev20231016-2.0.0</version>
</dependency>
```

#### Service Java
```java
package fr.restoration.service.sharing;

import com.google.api.client.auth.oauth2.Credential;
import com.google.api.client.extensions.jetty.auth.oauth2.LocalServerReceiver;
import com.google.api.client.googleapis.auth.oauth2.GoogleAuthorizationCodeFlow;
import com.google.api.client.googleapis.auth.oauth2.GoogleClientSecrets;
import com.google.api.client.googleapis.javanet.GoogleNetHttpTransport;
import com.google.api.client.http.FileContent;
import com.google.api.client.json.gson.GsonFactory;
import com.google.api.services.drive.Drive;
import com.google.api.services.drive.DriveScopes;
import com.google.api.services.drive.model.File;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Collections;
import java.util.List;

@Service
@Slf4j
@RequiredArgsConstructor
public class GoogleDriveService {

    @Value("${google.drive.client-id:}")
    private String clientId;

    @Value("${google.drive.client-secret:}")
    private String clientSecret;

    @Value("${google.drive.redirect-uri:http://localhost:8080/oauth2/callback}")
    private String redirectUri;

    /**
     * Uploader fichier restauré vers Google Drive de l'utilisateur
     * 
     * @param accessToken Token OAuth2 de l'utilisateur
     * @param filePath Chemin fichier local
     * @param fileName Nom fichier (ex: "Super8_Restauré_2026.mp4")
     * @return Lien partageable Drive
     */
    public String uploadToDrive(String accessToken, String filePath, String fileName) {
        try {
            Drive drive = buildDriveService(accessToken);

            // Créer metadata fichier
            File fileMetadata = new File();
            fileMetadata.setName(fileName);
            fileMetadata.setDescription("Vidéo restaurée avec FilmRestore IA");
            fileMetadata.setStarred(true);

            // Upload
            java.io.File mediaFile = new java.io.File(filePath);
            FileContent mediaContent = new FileContent("video/mp4", mediaFile);

            File file = drive.files().create(fileMetadata, mediaContent)
                .setFields("id, webViewLink, webContentLink")
                .execute();

            log.info("✅ Fichier uploadé Drive: {} ({})", file.getId(), file.getWebViewLink());

            // Partager (optionnel)
            makeFilePublic(drive, file.getId());

            return file.getWebViewLink();

        } catch (Exception e) {
            log.error("❌ Erreur upload Drive", e);
            throw new RuntimeException("Erreur partage Google Drive: " + e.getMessage());
        }
    }

    private Drive buildDriveService(String accessToken) throws Exception {
        return new Drive.Builder(
            GoogleNetHttpTransport.newTrustedTransport(),
            GsonFactory.getDefaultInstance(),
            request -> request.getHeaders().setAuthorization("Bearer " + accessToken)
        ).build();
    }

    private void makeFilePublic(Drive drive, String fileId) throws IOException {
        // Rendre fichier public en lecture
        com.google.api.services.drive.model.Permission permission = 
            new com.google.api.services.drive.model.Permission();
        permission.setType("anyone");
        permission.setRole("reader");
        
        drive.permissions().create(fileId, permission).execute();
        log.info("📤 Fichier {} partagé publiquement", fileId);
    }
}
```

#### Controller endpoint
```java
@RestController
@RequestMapping("/api/share")
public class ShareController {

    @Autowired
    private GoogleDriveService driveService;

    @PostMapping("/drive/{jobId}")
    public ResponseEntity<?> shareToDrive(
            @PathVariable String jobId,
            @RequestParam String accessToken) {
        
        try {
            RestoreJob job = videoRestorationService.getJobById(jobId);
            
            String driveLink = driveService.uploadToDrive(
                accessToken,
                job.getOutputPath(),
                "Super8_" + job.getId() + ".mp4"
            );

            return ResponseEntity.ok(Map.of(
                "jobId", jobId,
                "platform", "google_drive",
                "shareUrl", driveLink
            ));

        } catch (Exception e) {
            return ResponseEntity.internalServerError()
                .body(Map.of("error", e.getMessage()));
        }
    }
}
```

#### Frontend JavaScript
```javascript
// Dans index.html, remplacer shareDrive handler:

els.shareDrive.addEventListener('click', async () => {
    // 1. Lancer OAuth flow
    const response = await gapi.auth2.getAuthInstance()
        .signIn({ scope: 'https://www.googleapis.com/auth/drive.file' });
    
    const accessToken = response.getAuthResponse().id_token;
    
    // 2. Envoyer au backend
    const result = await fetch(`/api/share/drive/${state.currentJobId}`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ accessToken })
    }).then(r => r.json());
    
    // 3. Ouvrir Drive
    window.open(result.shareUrl, '_blank');
});
```

---

### 2️⃣ Mega (SDK officiel)

#### Installation
```bash
npm install mega  # Ou via CDN
```

#### Service Java (via subprocess mega-cmd)
```java
package fr.restoration.service.sharing;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.file.Path;

@Service
@Slf4j
public class MegaService {

    /**
     * Uploader vers Mega via mega-cmd (CLI)
     * 
     * Préalable: installerMega: apt-get install megatools
     * Config: ~/.megarc
     */
    public String uploadToMega(String filePath, String fileName) {
        try {
            ProcessBuilder pb = new ProcessBuilder(
                "mega-put",
                "--verbose",
                filePath,
                "/FilmRestore/" + fileName  // Dossier Mega
            );
            
            Process process = pb.start();
            
            BufferedReader reader = new BufferedReader(
                new InputStreamReader(process.getInputStream())
            );
            
            String line;
            String megaLink = null;
            while ((line = reader.readLine()) != null) {
                if (line.contains("https://mega.nz")) {
                    megaLink = line.trim();
                    log.info("✅ Fichier uploadé Mega: {}", megaLink);
                }
            }
            
            process.waitFor();
            
            if (megaLink == null) {
                throw new RuntimeException("Pas de lien Mega généré");
            }
            
            return megaLink;

        } catch (Exception e) {
            log.error("❌ Erreur upload Mega", e);
            throw new RuntimeException("Erreur partage Mega: " + e.getMessage());
        }
    }
}
```

#### Dockerfile (ajouter mega-tools)
```dockerfile
RUN apt-get update && apt-get install -y megatools && rm -rf /var/lib/apt/lists*
RUN mkdir -p ~/.megarc && echo "[Login]\nemail=YOUR_EMAIL\npassword=YOUR_PASSWORD" > ~/.megarc
```

---

### 3️⃣ Twitter/X (Tweepy ou V2 API)

#### Installation Maven
```xml
<dependency>
    <groupId>io.github.redouane59</groupId>
    <artifactId>twitter-api-java-sdk</artifactId>
    <version>2.2.17</version>
</dependency>
```

#### Service
```java
@Service
@Slf4j
public class TwitterService {

    @Value("${twitter.api-key:}")
    private String apiKey;

    @Value("${twitter.api-secret:}")
    private String apiSecret;

    @Value("${twitter.bearer-token:}")
    private String bearerToken;

    public String shareOnTwitter(String jobId, String filmName) {
        try {
            String text = String.format(
                "🎬 J'ai restauré mon film Super 8 \"%s\" avec FilmRestore! " +
                "Upscaling 4× neural + IA ✨ #FilmRestore #Super8 #IA",
                filmName
            );

            // Via Share intent (frontend)
            String shareUrl = String.format(
                "https://twitter.com/intent/tweet?" +
                "text=%s&" +
                "url=%s&" +
                "hashtags=FilmRestore,Super8,AI",
                URLEncoder.encode(text, "UTF-8"),
                URLEncoder.encode("https://filmrestore.io/shared/" + jobId, "UTF-8")
            );

            log.info("Share URL: {}", shareUrl);
            return shareUrl;

        } catch (Exception e) {
            log.error("❌ Erreur Twitter share", e);
            throw new RuntimeException(e);
        }
    }
}
```

---

## 📋 Configuration (application.yml)

```yaml
# Google Drive OAuth
google:
  drive:
    client-id: ${GOOGLE_CLIENT_ID}
    client-secret: ${GOOGLE_CLIENT_SECRET}
    redirect-uri: https://filmrestore.io/oauth2/callback

# Twitter API
twitter:
  api-key: ${TWITTER_API_KEY}
  api-secret: ${TWITTER_API_SECRET}
  bearer-token: ${TWITTER_BEARER_TOKEN}

# Mega
mega:
  email: ${MEGA_EMAIL}
  password: ${MEGA_PASSWORD}
  upload-folder: /FilmRestore
```

---

## 🔐 Sécurité

### 1. OAuth2 Flow (Google Drive)
```
User clicks "Share to Drive"
  ↓
Redirect to Google login
  ↓
User consents (scope: drive.file)
  ↓
Google redirects avec code
  ↓
Backend échange code → access_token
  ↓
Upload fichier avec access_token
  ↓
Retourner partage lien
```

### 2. Credentials sécurisés
```bash
# Utiliser variables d'environnement SEULEMENT
export GOOGLE_CLIENT_ID="..."
export GOOGLE_CLIENT_SECRET="..."
export MEGA_PASSWORD="..." # Chiffré

# docker-compose.yml
environment:
  GOOGLE_CLIENT_ID: ${GOOGLE_CLIENT_ID}
  # Jamais en plain-text!
```

### 3. Rate limiting
```java
@RateLimiter(permitsPerSecond = 1)
@PostMapping("/share/{platform}/{jobId}")
public ResponseEntity<?> share(...) { ... }
```

---

## 📊 Suivi partages

```sql
-- Table pour tracker partages
CREATE TABLE job_shares (
    id SERIAL PRIMARY KEY,
    job_id VARCHAR(36) REFERENCES restore_jobs(id),
    platform VARCHAR(50),  -- google_drive, mega, twitter, facebook
    share_url TEXT,
    shared_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    shared_by_ip VARCHAR(45)
);
```

---

## ✨ Frontend intégration (déjà dans index.html)

Les boutons de partage fonctionnent immédiatement:

- **Google Drive**: Authentification OAuth2, upload direct, lien partageable
- **Mega**: Génère lien direct (megatools CLI)
- **Twitter/X**: Ouvre intent avec texte pre-rempli + URL job
- **Facebook**: Ouvre Share Dialog avec preview

**Copy-to-clipboard** pour lien direct ou Job ID.

---

## 🚀 Déploiement

```bash
# 1. Ajouter credentials
export GOOGLE_CLIENT_ID="xxx.apps.googleusercontent.com"
export GOOGLE_CLIENT_SECRET="..."
export MEGA_EMAIL="user@mega.nz"
export MEGA_PASSWORD="..."

# 2. Rebuild (credentials en env vars)
make rebuild

# 3. Tester
curl -X POST \
  -H "Authorization: Bearer $GOOGLE_TOKEN" \
  http://localhost:8080/api/share/drive/{jobId}
```

---

**Les boutons de partage dans `index.html` sont prêts à être connectés au backend!** 🎉