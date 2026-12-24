# Saque para Android

App nativo (Kotlin + CameraX) para gravar jogos de vôlei com placar e marcação de lances.

- Montado automaticamente pelo GitHub Actions a cada mudança nesta pasta.
- Baixar a versão mais nova: https://github.com/sergiormlf-glitch/saque-volei/releases/latest/download/Saque.apk
- Os vídeos ficam em Movies/Saque e a planilha de lances em Download/Saque.
- Câmera: 1080p a 60 ou 30, 4K a 30 ou 60 (quando o celular aceita), zoom, grade, luz e cor travadas e modo ginásio.
- LANCE guarda os 30 s antes; LANCE LENTO guarda também os 10 s finais em câmera lenta (precisa de 60 quadros).
- Dois ângulos: no jogo, "Juntar outro ângulo" traz os vídeos do outro celular e acerta os dois pelo som.
- Assinatura: guarde a chave no segredo SAQUE_KEYSTORE_B64 do repositório (o cache do GitHub pode apagá-la).
- O código do jogo (3 letras) marca os arquivos de dois celulares para juntar na edição.
- A tela de gravação já tem um quadro reservado para uma segunda câmera ao vivo (interface FonteVideo em Fonte.kt); a ligação direta entre os celulares ainda não existe.
