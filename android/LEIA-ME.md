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
- Insta360 (X3, X4, X5) pelo Wi-Fi dela, com o protocolo oficial aberto OSC (Insta.kt): liga e para junto com o celular, mostra bateria e cartão, e traz só os trechos dos lances. Use o modo de uma lente só, com som.
- Na tela de gravação, ⚙ > Testar a Insta360 grava 6 segundos e confere conexão, cartão, lente, quadros, som e velocidade do Wi-Fi.
- Ao finalizar, o app pergunta se traz da câmera só os lances ou o jogo inteiro (Movies/Saque/Insta360), acerta pelo som e monta os lances com as duas imagens (Movies/Saque/Dois angulos).
- Editar as 2 imagens: escolher qual aparece em cada parte, câmera lenta, começo e fim. A edição fica no tempo do celular e vale para os dois vídeos; os originais não mudam (Edicao.kt e Montagem.kt).
- A imagem ao vivo da Insta360 ainda não aparece: precisa do SDK oficial, com usuário e senha pedidos em https://www.insta360.com/sdk/apply. O quadro da tela de gravação já está reservado para ela.
