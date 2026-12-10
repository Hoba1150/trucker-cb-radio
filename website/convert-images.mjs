import sharp from 'sharp';
import fs from 'fs';
import path from 'path';

const outDir = path.resolve('public/images');
fs.mkdirSync(outDir, { recursive: true });

const jobs = [
  {
    src: 'C:/Users/EL3ATTY/.gemini/antigravity/brain/05948be6-8ca5-4d14-9141-9b644a27f877/ld_hero_gaming_1796917431968.jpg',
    dest: path.join(outDir, 'ld-hero.webp'),
    width: 1280,
  },
  {
    src: 'C:/Users/EL3ATTY/.gemini/antigravity/brain/05948be6-8ca5-4d14-9141-9b644a27f877/ld_audio_engine_1796917443789.jpg',
    dest: path.join(outDir, 'ld-audio.webp'),
    width: 1100,
  },
  {
    src: 'C:/Users/EL3ATTY/.gemini/antigravity/brain/05948be6-8ca5-4d14-9141-9b644a27f877/ld_multi_games_1796917454162.jpg',
    dest: path.join(outDir, 'ld-games.webp'),
    width: 1100,
  },
];

for (const job of jobs) {
  await sharp(job.src)
    .resize({ width: job.width, withoutEnlargement: true })
    .webp({ quality: 84 })
    .toFile(job.dest);
  const stat = fs.statSync(job.dest);
  console.log(`Converted ${path.basename(job.dest)} -> ${(stat.size / 1024).toFixed(1)} KB`);
}
