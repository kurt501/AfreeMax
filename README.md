# AfreeMax — Application Indépendante Finale

Application Android autonome (`com.fort.afreemax`) installable **à côté** de votre ancienne appli sans la désinstaller ni la remplacer :
1. **Bloqueur VPN local sans root (`VpnService`)** ciblant uniquement `com.arround.afree` : bloque `afree-cloud.cfd` (vidéos/photos lourdes) tout en laissant passer `afree.app` et `afree-socket.cfd`.
2. **3 modes d'automatisation (`AccessibilityService`)** :
   - **Shorts rapide (≤ 3 s)** : vérifie le cœur orange (`94% × 64%`) avant de taper ; si déjà liké, passe au suivant.
   - **Shorts + Profil créateur** : like le Short, ouvre le profil du créateur (`@pseudo`), vérifie le mur 3 colonnes, like ses Shorts avec Retour auto + anti-doublon de pseudos, puis revient au fil Shorts.
   - **Onglet Vidéos** : ouvre les vidéos de l'onglet `Vidéos`, vérifie le cœur (`35% × 45%`), like si besoin, fait Retour et passe à la carte suivante.
