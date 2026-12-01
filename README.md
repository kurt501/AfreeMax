# AfreeMax v1.4 — Application Indépendante Auto-Calibrée

Application Android autonome (`com.fort.afreemax`) installable **à côté** de votre ancienne appli :
1. **Calibration automatique Marque & DPI (`DeviceProfile`)** : détecte la marque (Xiaomi/Redmi, Samsung, Tecno/Infinix/Itel, Oppo/Realme, etc.), le DPI, les barres système (3 boutons vs gestes) et ajuste automatiquement toutes les positions X/Y, vitesses et rayons de détection.
2. **Bloqueur VPN local sans root (`VpnService`)** ciblant uniquement `com.arround.afree` : bloque `afree-cloud.cfd`.
3. **Shorts + Profil créateur vérifié** : like le Short, confirme le cœur orange (2e appui si besoin), ouvre le profil, enchaîne vidéo 1 → like → retour → vidéo 2 → like → retour, puis passe au Short suivant.
4. **Onglet Vidéos 1 par 1** : mesure la hauteur réelle de chaque carte vidéo (+ `touchSlop`) pour faire passer exactement 1 bloc vidéo après l'autre sans jamais en sauter.