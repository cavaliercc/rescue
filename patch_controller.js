const fs = require('fs');

const path = 'backend/src/main/java/com/rescue/controller/ExternalOrderController.java';
let content = fs.readFileSync(path, 'utf8');

// 1. Add retry logic to doGetSampleImage call inside autoUpload
content = content.replace(
    /ResponseEntity<Object> resp = doGetSampleImage\(sampleUrl, token\);/,
    `ResponseEntity<Object> resp = null;
            for (int attempt = 1; attempt <= 3; attempt++) {
                try {
                    resp = doGetSampleImage(sampleUrl, token);
                    break;
                } catch (Exception e) {
                    if (attempt == 3) throw e;
                    log.warn("getRescueSampleImage failed on attempt {}, retrying...", attempt);
                    try { Thread.sleep(2000); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); }
                }
            }`
);

// 2. Increase Thread.sleep(1500) to Thread.sleep(3000) inside the photo upload loop
content = content.replace(
    /Thread\.sleep\(1500\); \/\/ Wait 1\.5 seconds to avoid rate limiting/,
    `Thread.sleep(3000); // Wait 3 seconds to avoid rate limiting`
);

fs.writeFileSync(path, content, 'utf8');
console.log('Patched ExternalOrderController.java');
